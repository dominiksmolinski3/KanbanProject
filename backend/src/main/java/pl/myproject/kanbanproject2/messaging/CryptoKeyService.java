package pl.myproject.kanbanproject2.messaging;

import jakarta.transaction.Transactional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.user.User;
import pl.myproject.kanbanproject2.user.auth.DeviceContext;
import pl.myproject.kanbanproject2.user.auth.RefreshToken;
import pl.myproject.kanbanproject2.user.auth.RefreshTokenRepository;

import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Service
public class CryptoKeyService {

    static final int MAX_ONE_TIME_PACKAGES = 200;

    private final MessagingProperties properties;
    private final IdentityKeyRepository identities;
    private final IdentityPinRepository pins;
    private final CryptoDeviceRepository devices;
    private final KeyPackageRepository keyPackages;
    private final RefreshTokenRepository sessions;
    private final PinService pinService;
    private final IdentityKeyMapper identityMapper;
    private final IdentityBackupMapper backupMapper;
    private final CryptoDeviceMapper deviceMapper;
    private final KeyDirectory keyDirectory;
    private final HistoryBackupRepository historyBackups;
    private final Clock clock;

    @Autowired
    public CryptoKeyService(MessagingProperties properties, IdentityKeyRepository identities,
                            IdentityPinRepository pins, CryptoDeviceRepository devices,
                            KeyPackageRepository keyPackages, RefreshTokenRepository sessions, PinService pinService,
                            IdentityKeyMapper identityMapper, IdentityBackupMapper backupMapper,
                            CryptoDeviceMapper deviceMapper, KeyDirectory keyDirectory,
                            HistoryBackupRepository historyBackups) {
        this(properties, identities, pins, devices, keyPackages, sessions, pinService, identityMapper, backupMapper,
                deviceMapper, keyDirectory, historyBackups, Clock.systemUTC());
    }

    CryptoKeyService(MessagingProperties properties, IdentityKeyRepository identities, IdentityPinRepository pins,
                     CryptoDeviceRepository devices, KeyPackageRepository keyPackages,
                     RefreshTokenRepository sessions, PinService pinService, IdentityKeyMapper identityMapper,
                     IdentityBackupMapper backupMapper, CryptoDeviceMapper deviceMapper, KeyDirectory keyDirectory,
                     HistoryBackupRepository historyBackups, Clock clock) {
        this.properties = properties;
        this.identities = identities;
        this.pins = pins;
        this.devices = devices;
        this.keyPackages = keyPackages;
        this.sessions = sessions;
        this.pinService = pinService;
        this.identityMapper = identityMapper;
        this.backupMapper = backupMapper;
        this.deviceMapper = deviceMapper;
        this.keyDirectory = keyDirectory;
        this.historyBackups = historyBackups;
        this.clock = clock;
    }

    @Transactional
    public CryptoStatusDto status(User caller) {
        if (!properties.enabled()) {
            return new CryptoStatusDto(false, null, null, List.of(), null);
        }
        IdentityKeyDto identity = identities.findById(caller.getId()).map(identityMapper).orElse(null);
        HistoryBackupDto historyBackup = historyBackups.findById(caller.getId()).map(HistoryBackupDto::of).orElse(null);
        return new CryptoStatusDto(true, identity, pinService.status(caller), liveDevices(caller, clock.instant()),
                historyBackup);
    }

    @Transactional
    public IdentityKeyDto createIdentity(User caller, IdentityKeyRequest request) {
        requireEnabled();
        requirePublicKey(request.publicKey());
        if (identities.existsById(caller.getId())) {
            throw new GlobalException(ExceptionIdentifier.IDENTITY_KEY_EXISTS,
                    "This account already has a messaging identity key");
        }
        Instant now = clock.instant();
        IdentityKey identity = new IdentityKey(caller, request.publicKey(), request.wrappedPrivate(), now);
        addMlDsaFrom(identity, request);
        IdentityKey saved = identities.save(identity);
        keyDirectory.identityChanged(caller, saved.subject(), now);
        log.info("Created a messaging identity key for user {}", caller.getId());
        return identityMapper.apply(saved);
    }

    @Transactional
    public IdentityKeyDto replaceIdentity(User caller, IdentityKeyRequest request) {
        requireEnabled();
        requirePublicKey(request.publicKey());
        requireBindingIfHybrid(request);
        IdentityKey identity = requireIdentity(caller);
        Instant now = clock.instant();
        List<CryptoDevice> live = devices.findLiveFor(caller);
        keyPackages.deleteAllOf(caller);
        int revoked = devices.revokeAllFor(caller, now);
        keyDirectory.devicesRevoked(live, now);
        pins.findById(caller.getId()).ifPresent(pins::delete);
        historyBackups.findById(caller.getId()).ifPresent(historyBackups::delete);
        identity.replace(request.publicKey(), request.wrappedPrivate(), now);
        addMlDsaFrom(identity, request);
        IdentityKey saved = identities.save(identity);
        keyDirectory.identityChanged(caller, saved.subject(), now);
        log.info("Replaced the messaging identity key for user {} and revoked {} device(s)", caller.getId(), revoked);
        return identityMapper.apply(saved);
    }

    @Transactional
    public IdentityBackupDto backup(User caller) {
        requireEnabled();
        IdentityKey identity = requireIdentity(caller);
        if (!identity.hasRecoveryKey()) {
            throw new GlobalException(ExceptionIdentifier.IDENTITY_KEY_NOT_FOUND,
                    "This account has no recovery key");
        }
        return backupMapper.apply(identity);
    }

    @Transactional
    public IdentityKeyDto setRecoveryKey(User caller, RecoveryWrapRequest request) {
        requireEnabled();
        IdentityKey identity = requireIdentity(caller);
        if (!IdentitySignatures.verify(identity, IdentitySignatures.Artifact.RECOVERY_WRAP, request.signature(),
                request.signatureMlDsa(), request.wrappedPrivate())) {
            throw new GlobalException(ExceptionIdentifier.INVALID_CRYPTO_KEY,
                    "The recovery key is not signed by the identity key");
        }
        identity.wrapForRecovery(request.wrappedPrivate());
        return identityMapper.apply(identities.save(identity));
    }

    @Transactional
    public CryptoDeviceDto registerDevice(User caller, RegisterDeviceRequest request, String userAgent) {
        requireEnabled();
        IdentityKey identity = requireIdentity(caller);
        Instant now = clock.instant();
        UUID chain = liveChainOf(caller, request.sessionId(), now);
        if (!IdentitySignatures.isCredentialOf(caller.getId(), request.credential())
                || !IdentitySignatures.verify(identity, IdentitySignatures.Artifact.DEVICE_KEY,
                request.identitySignature(), request.identitySignatureMlDsa(), request.signatureKey(),
                request.credential())) {
            throw new GlobalException(ExceptionIdentifier.INVALID_CRYPTO_KEY,
                    "The device signature does not match the identity key");
        }
        requireDistinct(request.keyPackages());
        requireAtMostOneLastResort(request.keyPackages());

        List<CryptoDevice> onChain = devices.findLiveOnChain(chain);
        keyPackages.deleteAllOnChain(chain);
        int replaced = devices.revokeOnChain(chain, now);
        keyDirectory.devicesRevoked(onChain, now);
        CryptoDevice device = devices.save(new CryptoDevice(caller, chain, request.signatureKey(),
                request.credential(), request.identitySignature(),
                identity.isHybrid() ? request.identitySignatureMlDsa() : null, label(userAgent), now));
        store(device, request.keyPackages(), now);
        keyDirectory.deviceAdded(device, now);
        log.info("Registered messaging device {} for user {} (replaced {})", device.getId(), caller.getId(), replaced);
        return deviceMapper.apply(new LiveCryptoDevice(device, request.sessionId(),
                suitesOf(List.of(device)).getOrDefault(device.getId(), List.of())));
    }

    @Transactional
    public IdentityKeyDto upgradeIdentity(User caller, IdentityUpgradeRequest request) {
        requireEnabled();
        IdentityKey identity = identities.findForUpdate(caller.getId())
                .orElseThrow(() -> new GlobalException(ExceptionIdentifier.IDENTITY_KEY_NOT_FOUND,
                        "This account has no messaging identity key yet"));
        if (identity.isHybrid()) {
            throw new GlobalException(ExceptionIdentifier.IDENTITY_KEY_EXISTS,
                    "The identity key already has an ML-DSA key");
        }
        if (!IdentitySignatures.bindingHolds(identity.getPublicKey(), request.publicKeyMlDsa(),
                request.bindingSignature(), request.bindingSignatureMlDsa())) {
            throw new GlobalException(ExceptionIdentifier.INVALID_CRYPTO_KEY,
                    "The ML-DSA key is not bound to the identity key");
        }
        Map<Long, byte[]> signatures = new HashMap<>();
        request.devices().forEach(device -> signatures.put(device.id(), device.identitySignatureMlDsa()));
        List<CryptoDevice> live = devices.findLiveFor(caller);
        for (CryptoDevice device : live) {
            if (!IdentitySignatures.verifyMlDsa(request.publicKeyMlDsa(), signatures.get(device.getId()),
                    IdentitySignatures.DEVICE_ML_DSA, device.getSignatureKey(), device.getCredential())) {
                throw new GlobalException(ExceptionIdentifier.INVALID_CRYPTO_KEY,
                        "Every device must be signed with the ML-DSA key");
            }
        }
        live.forEach(device -> device.signWithMlDsa(signatures.get(device.getId())));
        devices.saveAll(live);
        identity.addMlDsa(request.publicKeyMlDsa(), request.bindingSignature(), request.bindingSignatureMlDsa());
        IdentityKey saved = identities.save(identity);
        keyDirectory.identityChanged(caller, saved.subject(), clock.instant());
        log.info("Added an ML-DSA key to the messaging identity of user {} and {} device(s)", caller.getId(),
                live.size());
        return identityMapper.apply(saved);
    }

    @Transactional
    public CryptoDeviceDto attachSession(User caller, Long deviceId, AttachSessionRequest request, String userAgent) {
        requireEnabled();
        Instant now = clock.instant();
        CryptoDevice device = requireLiveDevice(caller, deviceId);
        UUID chain = liveChainOf(caller, request.sessionId(), now);
        if (!chain.equals(device.getSessionChain())) {
            List<CryptoDevice> displaced = devices.findLiveFor(caller).stream()
                    .filter(other -> !other.getId().equals(deviceId) && chain.equals(other.getSessionChain()))
                    .toList();
            displaced.forEach(other -> {
                other.revokeAt(now);
                keyPackages.deleteAllOfDevice(other);
            });
            keyDirectory.devicesRevoked(displaced, now);
        }
        device.attachTo(chain, label(userAgent), now);
        devices.save(device);
        return deviceMapper.apply(new LiveCryptoDevice(device, request.sessionId(),
                suitesOf(List.of(device)).getOrDefault(device.getId(), List.of())));
    }

    @Transactional
    public void forgetDevice(User caller, Long deviceId) {
        requireEnabled();
        CryptoDevice device = requireLiveDevice(caller, deviceId);
        Instant now = clock.instant();
        device.revokeAt(now);
        devices.save(device);
        keyPackages.deleteAllOfDevice(device);
        keyDirectory.devicesRevoked(List.of(device), now);
        log.info("Forgot messaging device {} for user {}", deviceId, caller.getId());
    }

    @Transactional
    public KeyPackageCountDto uploadKeyPackages(User caller, Long deviceId, KeyPackagesRequest request) {
        requireEnabled();
        CryptoDevice device = requireLiveDevice(caller, deviceId);
        requireDistinct(request.keyPackages());
        requireAtMostOneLastResort(request.keyPackages());
        Map<MlsSuite, Long> oneTime = request.keyPackages().stream()
                .filter(upload -> !upload.lastResort())
                .collect(Collectors.groupingBy(upload -> MlsSuite.of(upload.suite()), Collectors.counting()));
        oneTime.forEach((suite, added) -> {
            if (keyPackages.countByDeviceAndSuiteAndLastResortFalse(device, suite.id()) + added
                    > MAX_ONE_TIME_PACKAGES) {
                throw new GlobalException(ExceptionIdentifier.INVALID_KEY_PACKAGES,
                        "A device can have at most " + MAX_ONE_TIME_PACKAGES + " key packages for one cipher suite");
            }
        });
        Set<MlsSuite> joinable = keyPackages.findClaimableSuites(List.of(device)).stream()
                .map(claimable -> MlsSuite.of(claimable.getSuite()))
                .collect(Collectors.toSet());
        Instant now = clock.instant();
        store(device, request.keyPackages(), now);
        device.seenAt(now);
        devices.save(device);
        if (request.keyPackages().stream()
                .anyMatch(upload -> upload.lastResort() && !joinable.contains(MlsSuite.of(upload.suite())))) {
            keyDirectory.suitesAdded(device);
        }
        return new KeyPackageCountDto(keyPackages.countByDeviceAndSuiteAndLastResortFalse(device, MlsSuite.X25519.id()));
    }

    private List<CryptoDeviceDto> liveDevices(User caller, Instant now) {
        List<CryptoDevice> live = devices.findLiveFor(caller);
        if (live.isEmpty()) {
            return List.of();
        }
        Map<UUID, Long> sessionByChain = new HashMap<>();
        List<RefreshToken> liveSessions =
                sessions.findByUserAndRevokedAtIsNullAndExpiresAtAfterOrderByIssuedAtDesc(caller, now);
        for (RefreshToken token : liveSessions) {
            sessionByChain.putIfAbsent(token.getChainId(), token.getId());
        }
        Map<Long, List<SuiteKeyPackagesDto>> suites = suitesOf(live);
        return live.stream()
                .map(device -> new LiveCryptoDevice(device, sessionByChain.get(device.getSessionChain()),
                        suites.getOrDefault(device.getId(), List.of())))
                .map(deviceMapper)
                .toList();
    }

    private UUID liveChainOf(User caller, Long sessionId, Instant now) {
        UUID chain = sessions.findById(sessionId)
                .filter(token -> token.getUser().getId().equals(caller.getId()))
                .map(RefreshToken::getChainId)
                .orElseThrow(() -> new GlobalException(ExceptionIdentifier.SESSION_NOT_FOUND,
                        "Session not found"));
        if (!sessions.existsByChainIdAndRevokedAtIsNullAndExpiresAtAfter(chain, now)) {
            throw new GlobalException(ExceptionIdentifier.SESSION_NOT_FOUND, "That session has already ended");
        }
        return chain;
    }

    private CryptoDevice requireLiveDevice(User caller, Long deviceId) {
        return devices.findLive(caller, deviceId)
                .orElseThrow(() -> new GlobalException(ExceptionIdentifier.CRYPTO_DEVICE_NOT_FOUND,
                        "Messaging device not found"));
    }

    private Map<Long, List<SuiteKeyPackagesDto>> suitesOf(List<CryptoDevice> live) {
        Map<Long, List<SuiteKeyPackagesDto>> suites = new HashMap<>();
        for (KeyPackageRepository.DeviceKeyPackageCount count : keyPackages.countByDeviceAndSuite(live)) {
            suites.computeIfAbsent(count.getDeviceId(), id -> new ArrayList<>())
                    .add(new SuiteKeyPackagesDto(count.getSuite(), count.getOneTime(), count.getLastResorts() > 0));
        }
        return suites;
    }

    private void store(CryptoDevice device, List<KeyPackageUpload> uploads, Instant now) {
        Set<Integer> replaced = uploads.stream()
                .filter(KeyPackageUpload::lastResort)
                .map(upload -> MlsSuite.of(upload.suite()).id())
                .collect(Collectors.toSet());
        if (!replaced.isEmpty()) {
            keyPackages.deleteLastResortsOf(device, replaced);
        }
        keyPackages.saveAll(uploads.stream()
                .map(upload -> new KeyPackage(device, upload.ref(), upload.data(), upload.lastResort(),
                        MlsSuite.of(upload.suite()), now))
                .toList());
    }

    private IdentityKey requireIdentity(User caller) {
        return identities.findById(caller.getId())
                .orElseThrow(() -> new GlobalException(ExceptionIdentifier.IDENTITY_KEY_NOT_FOUND,
                        "This account has no messaging identity key yet"));
    }

    private void requireEnabled() {
        if (!properties.enabled()) {
            throw new GlobalException(ExceptionIdentifier.MESSAGING_UNAVAILABLE,
                    "Encrypted messages are not available");
        }
    }

    private static String label(String userAgent) {
        return new DeviceContext(null, userAgent).userAgent();
    }

    private static void addMlDsaFrom(IdentityKey identity, IdentityKeyRequest request) {
        requireBindingIfHybrid(request);
        if (request.publicKeyMlDsa() != null) {
            identity.addMlDsa(request.publicKeyMlDsa(), request.bindingSignature(), request.bindingSignatureMlDsa());
        }
    }

    private static void requireBindingIfHybrid(IdentityKeyRequest request) {
        if (request.publicKeyMlDsa() == null) {
            return;
        }
        if (!IdentitySignatures.bindingHolds(request.publicKey(), request.publicKeyMlDsa(), request.bindingSignature(),
                request.bindingSignatureMlDsa())) {
            throw new GlobalException(ExceptionIdentifier.INVALID_CRYPTO_KEY,
                    "The ML-DSA key is not bound to the identity key");
        }
    }

    private static void requirePublicKey(byte[] publicKey) {
        if (!IdentitySignatures.isPublicKey(publicKey)) {
            throw new GlobalException(ExceptionIdentifier.INVALID_CRYPTO_KEY,
                    "The identity key is not a valid Ed25519 key");
        }
    }

    private static void requireDistinct(List<KeyPackageUpload> uploads) {
        Set<ByteBuffer> refs = new HashSet<>();
        for (KeyPackageUpload upload : uploads) {
            if (!refs.add(ByteBuffer.wrap(upload.ref()))) {
                throw new GlobalException(ExceptionIdentifier.INVALID_KEY_PACKAGES,
                        "The same key package was sent twice");
            }
        }
    }

    private static void requireAtMostOneLastResort(List<KeyPackageUpload> uploads) {
        Set<MlsSuite> seen = new HashSet<>();
        for (KeyPackageUpload upload : uploads) {
            if (upload.lastResort() && !seen.add(MlsSuite.of(upload.suite()))) {
                throw new GlobalException(ExceptionIdentifier.INVALID_KEY_PACKAGES,
                        "A device can have only one last-resort key package for a cipher suite");
            }
        }
    }
}
