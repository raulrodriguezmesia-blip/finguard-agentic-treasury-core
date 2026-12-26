package com.airwallex.finguard.architecture;

import com.airwallex.finguard.repository.AccountRepository;
import com.airwallex.finguard.service.AirwallexAPIService;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * R1: Architecture tests that prevent financial execution bypass reintroduction.
 *
 * TreasuryExecutionGateway is the ONLY class allowed to invoke provider execution
 * (AirwallexAPIService.executeFxConversion) or balance mutations
 * (AccountRepository.debitBalance / creditBalance). Controllers and the
 * evaluation service MUST NOT bypass the gateway.
 *
 * Uses explicit DescribedPredicate<JavaMethodCall> (stable API in ArchUnit 1.2.1)
 * rather than the fluent methods()/target() builders. "noClasses()" negates the
 * rule, so "no class outside the execution package calls provider execution".
 */
@AnalyzeClasses(packages = "com.airwallex.finguard")
public class GatewayBoundaryArchUnitTest {

    /**
     * Predicate: a call to AirwallexAPIService.executeFxConversion (provider execution).
     */
    private static final DescribedPredicate<JavaMethodCall> PROVIDER_EXECUTION =
        new DescribedPredicate<JavaMethodCall>("call to AirwallexAPIService.executeFxConversion") {
            @Override
            public boolean test(JavaMethodCall call) {
                return call.getTarget().getOwner().equals(AirwallexAPIService.class)
                    && call.getName().equals("executeFxConversion");
            }
        };

    /**
     * Predicate: a call to AccountRepository.debitBalance or creditBalance (balance mutation).
     */
    private static final DescribedPredicate<JavaMethodCall> BALANCE_MUTATION =
        new DescribedPredicate<JavaMethodCall>("call to AccountRepository.debitBalance/creditBalance") {
            @Override
            public boolean test(JavaMethodCall call) {
                if (!call.getTarget().getOwner().equals(AccountRepository.class)) {
                    return false;
                }
                return call.getName().equals("debitBalance") || call.getName().equals("creditBalance");
            }
        };

    /**
     * No class outside the execution package may invoke provider execution.
     */
    @ArchTest
    static final ArchRule onlyGatewayMayCallProvider =
        noClasses()
            .that().resideOutsideOfPackage("com.airwallex.finguard.execution")
            .should().callMethodWhere(PROVIDER_EXECUTION);

    /**
     * Controllers MUST NOT invoke the provider execution method.
     */
    @ArchTest
    static final ArchRule controllersMayNotInvokeProvider =
        noClasses()
            .that().resideInAPackage("com.airwallex.finguard.controller")
            .should().callMethodWhere(PROVIDER_EXECUTION);

    /**
     * TreasuryControllerService (evaluation context) must not invoke provider execution.
     */
    @ArchTest
    static final ArchRule evaluationServiceMayNotCallProvider =
        noClasses()
            .that().haveSimpleName("TreasuryControllerService")
            .should().callMethodWhere(PROVIDER_EXECUTION);

    /**
     * No class outside the execution package may mutate balances directly.
     */
    @ArchTest
    static final ArchRule onlyGatewayMayMutateBalances =
        noClasses()
            .that().resideOutsideOfPackage("com.airwallex.finguard.execution")
            .should().callMethodWhere(BALANCE_MUTATION);
}
