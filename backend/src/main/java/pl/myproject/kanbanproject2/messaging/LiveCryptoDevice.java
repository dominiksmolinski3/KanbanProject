package pl.myproject.kanbanproject2.messaging;

import java.util.List;

public record LiveCryptoDevice(CryptoDevice device, Long sessionId, List<SuiteKeyPackagesDto> suites) {

    public long keyPackages(MlsSuite suite) {
        return suites.stream().filter(each -> each.suite() == suite.id()).mapToLong(SuiteKeyPackagesDto::keyPackages).sum();
    }
}
