package net.gofferje.takx.matrix.ui;

import net.gofferje.takx.matrix.model.SecurityStatus;
import net.gofferje.takx.matrix.model.VerificationFlow;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings("PMD.UnitTestContainsTooManyAsserts")
class SecurityDialogTest
{
    private static SecurityStatus status(String verification, boolean crossSigning)
    {
        return new SecurityStatus(
            verification, "enabled", crossSigning, crossSigning, crossSigning, crossSigning,
            "@alice:gofferje.net", "DEVICE", null, null);
    }

    private static VerificationFlow flow(String state)
    {
        return new VerificationFlow(
            "flow", state, false, List.of(), null, List.of(), null, "OTHER",
            false, false);
    }

    @Test
    void verifiedDeviceWithCrossSigningDoesNotOfferVerification()
    {
        SecurityStatus verified = status("verified", true);
        assertThat(SecurityDialog.verificationSecured(verified)).isTrue();
        assertThat(SecurityDialog.canOfferStart(verified, null)).isFalse();
        assertThat(SecurityDialog.canOfferStart(verified, flow("done"))).isFalse();
    }

    @Test
    void doneFlowHidesStartImmediatelyEvenBeforeCrossSigningStatusUpdates()
    {
        SecurityStatus verifiedWithoutCrossSigning = status("verified", false);
        assertThat(SecurityDialog.canOfferStart(verifiedWithoutCrossSigning, flow("done"))).isFalse();
        assertThat(SecurityDialog.canOfferStart(verifiedWithoutCrossSigning, null)).isTrue();
    }

    @Test
    void activeFlowDoesNotOfferStartAgain()
    {
        SecurityStatus unverified = status("unverified", false);
        assertThat(SecurityDialog.canOfferStart(unverified, flow("keysExchanged"))).isFalse();
        assertThat(SecurityDialog.canOfferStart(unverified, flow("cancelled"))).isTrue();
        assertThat(SecurityDialog.canOfferStart(unverified, flow("done"))).isFalse();
    }
}
