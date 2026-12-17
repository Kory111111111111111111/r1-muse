package dev.cameronpak.muser1.pairing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneLinkBondPolicyTest {
    @Test fun detectsStaticPublicAddressFromLePrivacyProperty() {
        assertTrue(PhoneLinkBondPolicy.isStaticPublicAddress { "false" })
        assertTrue(PhoneLinkBondPolicy.isStaticPublicAddress { " FALSE \n" })
        assertFalse(PhoneLinkBondPolicy.isStaticPublicAddress { "true" })
        assertFalse(PhoneLinkBondPolicy.isStaticPublicAddress { "" })
        assertFalse(PhoneLinkBondPolicy.isStaticPublicAddress { null })
    }

    @Test fun bondsOnlyWhenAddressRotatesAndAndroidRpaToggleIsEnabled() {
        assertFalse(PhoneLinkBondPolicy.shouldAutoBond(staticPublicAddress = true, androidRpaBondingEnabled = false))
        assertFalse(PhoneLinkBondPolicy.shouldAutoBond(staticPublicAddress = true, androidRpaBondingEnabled = true))
        assertFalse(PhoneLinkBondPolicy.shouldAutoBond(staticPublicAddress = false, androidRpaBondingEnabled = false))
        assertTrue(PhoneLinkBondPolicy.shouldAutoBond(staticPublicAddress = false, androidRpaBondingEnabled = true))
    }
}
