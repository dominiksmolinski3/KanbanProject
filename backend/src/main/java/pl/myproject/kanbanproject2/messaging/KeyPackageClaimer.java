package pl.myproject.kanbanproject2.messaging;

import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class KeyPackageClaimer {

    private final KeyPackageRepository keyPackages;

    @Transactional
    public Map<Long, byte[]> claim(Collection<Long> deviceIds, MlsSuite suite) {
        if (deviceIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, byte[]> claimed = new HashMap<>();
        List<KeyPackage> oneTime = keyPackages.lockOneTimePerDevice(deviceIds, suite.id());
        oneTime.forEach(keyPackage -> claimed.put(keyPackage.getDevice().getId(), keyPackage.getData()));
        keyPackages.deleteAllByIdInBatch(oneTime.stream().map(KeyPackage::getId).toList());

        List<Long> usedUp = deviceIds.stream().filter(id -> !claimed.containsKey(id)).toList();
        if (!usedUp.isEmpty()) {
            keyPackages.findLastResorts(usedUp, suite.id())
                    .forEach(keyPackage -> claimed.put(keyPackage.getDevice().getId(), keyPackage.getData()));
        }
        return claimed;
    }
}
