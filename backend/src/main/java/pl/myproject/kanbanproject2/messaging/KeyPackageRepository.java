package pl.myproject.kanbanproject2.messaging;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import pl.myproject.kanbanproject2.user.User;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface KeyPackageRepository extends JpaRepository<KeyPackage, Long> {

    long countByDeviceAndSuiteAndLastResortFalse(CryptoDevice device, int suite);

    @Query("SELECT keyPackage.device.id AS deviceId, keyPackage.suite AS suite, "
            + "SUM(CASE WHEN keyPackage.lastResort = true THEN 0 ELSE 1 END) AS oneTime, "
            + "SUM(CASE WHEN keyPackage.lastResort = true THEN 1 ELSE 0 END) AS lastResorts "
            + "FROM KeyPackage keyPackage WHERE keyPackage.device IN :devices "
            + "GROUP BY keyPackage.device.id, keyPackage.suite ORDER BY keyPackage.suite")
    List<DeviceKeyPackageCount> countByDeviceAndSuite(@Param("devices") Collection<CryptoDevice> devices);

    @Query("SELECT DISTINCT keyPackage.device.id AS deviceId, keyPackage.suite AS suite FROM KeyPackage keyPackage "
            + "WHERE keyPackage.device IN :devices AND keyPackage.lastResort = true ORDER BY keyPackage.suite")
    List<DeviceSuite> findClaimableSuites(@Param("devices") Collection<CryptoDevice> devices);

    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM KeyPackage keyPackage WHERE keyPackage.device = :device AND keyPackage.lastResort = true "
            + "AND keyPackage.suite IN :suites")
    int deleteLastResortsOf(@Param("device") CryptoDevice device, @Param("suites") Collection<Integer> suites);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM KeyPackage keyPackage WHERE keyPackage.device.id IN "
            + "(SELECT device.id FROM CryptoDevice device WHERE device.user = :user)")
    int deleteAllOf(@Param("user") User user);

    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM KeyPackage keyPackage WHERE keyPackage.device = :device")
    int deleteAllOfDevice(@Param("device") CryptoDevice device);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM KeyPackage keyPackage WHERE keyPackage.device.id IN "
            + "(SELECT device.id FROM CryptoDevice device WHERE device.sessionChain = :chain)")
    int deleteAllOnChain(@Param("chain") UUID chain);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM KeyPackage keyPackage WHERE keyPackage.device.id IN "
            + "(SELECT device.id FROM CryptoDevice device WHERE device.revokedAt IS NOT NULL)")
    int deleteOfRevokedDevices();

    @Query(value = """
            SELECT unused.* FROM crypto_devices device
            CROSS JOIN LATERAL (
                SELECT * FROM key_packages
                WHERE device_id = device.id AND suite = :suite AND last_resort = false
                ORDER BY id
                LIMIT 1
                FOR UPDATE SKIP LOCKED
            ) unused
            WHERE device.id IN (:deviceIds)
            """, nativeQuery = true)
    List<KeyPackage> lockOneTimePerDevice(@Param("deviceIds") Collection<Long> deviceIds, @Param("suite") int suite);

    @Query("SELECT keyPackage FROM KeyPackage keyPackage WHERE keyPackage.device.id IN :deviceIds "
            + "AND keyPackage.suite = :suite AND keyPackage.lastResort = true ORDER BY keyPackage.id")
    List<KeyPackage> findLastResorts(@Param("deviceIds") Collection<Long> deviceIds, @Param("suite") int suite);

    interface DeviceKeyPackageCount {
        Long getDeviceId();

        int getSuite();

        long getOneTime();

        long getLastResorts();
    }

    interface DeviceSuite {
        Long getDeviceId();

        int getSuite();
    }
}
