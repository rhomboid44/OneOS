package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The experimental tester build (-Poneos.a17OnA16=true, [Experimental.a17OnA16]): One UI 9.5 on phones still on
 * One UI 8.0/8.5. Off, every rule is the normal build's; on, only that pair gets through. The global flag is never
 * set here: the profiles and gates take it as a parameter.
 */
class ExperimentalA17OnA16Test {
    private val patches = File(System.getProperty("oneos.installdFixture") ?: "../../../switcher/patches/host_installd.txt").parentFile
    private val a90 = File(patches, "host_installd.txt").readText()
    private val a85 = File(patches, "host_installd_a16.txt").readText()
    private val a80 = javaClass.getResource("/host_installd_oneui80.txt")!!.readText()
    private val tester = Profiles.withOneUi95OnA16(Profiles.STABLE)

    private fun table(text: String) =
        InstalldDerivation(InstalldTableFormat.parseLegacy(text), "/system/framework/services.jar", "classes.dex", null, emptyList(), null)

    private fun bar(model: String, device: String, soc: SocProps, oneUi: String = "80000", sdk: Int = 36) = Fixtures.facts(
        model = model, device = device, soc = soc, oneUi = oneUi, sdk = sdk,
        panels = listOf(Panel(0, "Built-in Screen", 1080, 2340, 400f, 400f)), hinge = false, inputs = listOf("hall", "sec_touchscreen"),
    ).copy(androidRelease = if (sdk == 36) "16" else "17")

    private val s22Ultra = bar("SM-S908B", "b0q", SocProps(manufacturer = "QTI", model = "SM8450"))
    private val a56 = bar("SM-A566B", "a56x", SocProps(manufacturer = "Samsung", model = "s5e8855"), oneUi = "80500")

    private fun staged(p: PhoneProfile, image: String, set: String?) =
        StageState(emptyList(), emptyList(), false, StageMarker(4, p.id, image, set, 1_792_000_000), true)

    private fun switch(f: DeviceFacts, installd: String, stage: StageState?, on: Boolean, profiles: List<PhoneProfile>) = SwitchGates.evaluate(
        GatePhase.SWITCH,
        GateInput(
            f, false, false, table(installd), stage ?: StageState(emptyList(), emptyList(), false, null, false),
            expectedInstalld = a90, expectedInstalldA16 = a85, appVersionCode = 4, a17OnA16 = on,
        ),
        profiles,
    )

    @Test
    fun offByDefaultAndTheNormalProfilesStay() {
        assertFalse(Experimental.a17OnA16)
        assertSame(Profiles.STABLE, Profiles.BUILT_IN)
        assertEquals(PackageSets.ID_ONEUI95, Profiles.S_ULTRA_8450.choice(Images.ID_ONEUI95)?.packageSetId)
        assertEquals(Experimental.a17OnA16Pair(36, Images.ONEUI95), false)
        assertTrue(Experimental.a17OnA16Pair(36, Images.ONEUI95, on = true))
        // Any SDK 37 image on an SDK 36 phone when the flag is on; never on SDK 37, SDK 36 images, or flag off.
        assertFalse(Experimental.a17OnA16Pair(37, Images.ONEUI95, on = true))
        assertTrue(Experimental.a17OnA16Pair(36, Images.FIND_X9U_IN_1105, on = true))
        assertTrue(Images.ALL.filter { it.sdk == 37 }.all { Experimental.a17OnA16Pair(36, it, on = true) })
        assertTrue(Images.ALL.filter { it.sdk == 37 }.none { Experimental.a17OnA16Pair(36, it, on = false) })
        assertFalse(Experimental.a17OnA16Pair(36, Images.OXYGEN16, on = true))
        assertFalse(Experimental.a17OnA16Pair(36, null, on = true))
    }

    /**
     * One UI 9.5 on every enabled phone: the plain One UI 9.5 set swapped for the One UI 8 one where a phone offers it;
     * Folds with their own Fold8 set unchanged.
     */
    @Test
    fun theTesterBuildOffersOneUi95Everywhere() {
        assertEquals(Profiles.STABLE.map { it.id }, tester.map { it.id })
        for ((stable, test) in Profiles.STABLE.zip(tester)) {
            if (stable.enabled && stable.choices.any { it.imageId == Images.ID_ONEUI95 && it.packageSetId == PackageSets.ID_ONEUI95 }) {
                assertEquals(stable.id, stable.choices.map {
                    if (it.imageId == Images.ID_ONEUI95 && it.packageSetId == PackageSets.ID_ONEUI95) it.copy(packageSetId = PackageSets.ID_ONEUI95_A16) else it
                }, test.choices)
                assertEquals(stable.id, stable.copy(choices = test.choices), test)
            } else {
                assertSame(stable.id, stable, test)
            }
        }
        assertTrue(tester.filter { it.enabled }.all { it.choice(Images.ID_ONEUI95) != null })
        val swapped = tester.filter { p ->
            val stable = Profiles.byId(p.id, Profiles.STABLE)!!
            stable.choice(Images.ID_ONEUI95)?.packageSetId == PackageSets.ID_ONEUI95 && p.choice(Images.ID_ONEUI95)?.packageSetId == PackageSets.ID_ONEUI95_A16
        }.map { it.id }.toSet()
        assertEquals(PackageSets.ID_ONEUI95_A16, tester.first { it.id == Profiles.A35.id }.choice(Images.ID_ONEUI95)!!.packageSetId)
        assertTrue(swapped.containsAll(setOf(Profiles.S_ULTRA_8450.id, Profiles.S_ULTRA_9925.id, Profiles.A06.id, Profiles.A07_5G.id, Profiles.TAB_A9.id)))
        assertEquals(Profiles.STABLE.filter { it.enabled && it.id != Profiles.ID_F8U && it.id != Profiles.ID_FOLD8 }.map { it.id }.toSet(), swapped)
    }

    @Test
    fun installdTablesOfOneUi8OnlyForThePair() {
        assertEquals(setOf(InstalldExpected.SHA256, InstalldExpected.SHA256_95), InstalldExpected.accepted(37))
        assertEquals(
            setOf(InstalldExpected.SHA256, InstalldExpected.SHA256_95, InstalldExpected.SHA256_A16, InstalldExpected.SHA256_A16_ONEUI80),
            InstalldExpected.accepted(37, a17OnA16 = true),
        )
        assertEquals(InstalldExpected.accepted(36), InstalldExpected.accepted(36, a17OnA16 = true))
        for (t in listOf(a85, a80)) {
            assertTrue(InstalldExpected.problems(table(t), a90, 37).isNotEmpty())
            assertEquals(emptyList<String>(), InstalldExpected.problems(table(t), a90, 37, a17OnA16 = true))
        }
    }

    /** ColorOS 17 on the S22s (0.5.51 tester build): swaps to its One UI 8 set in place; the regular X9U set is refused. */
    @Test
    fun colorOsOnS22UltraOnOneUi8() {
        val cos = Profiles.withColorOsOnA16(tester)
        val p = cos.first { it.id == Profiles.S_ULTRA_8450.id }
        val choice = p.choice(Images.ID_FIND_X9U_IN_1105)!!
        assertEquals(PackageSets.ID_X9U_IN_1105_A16, choice.packageSetId)
        assertEquals(0, p.choices.indexOf(choice))
        // With hostSdk=0 only the S22 series takes it; with hostSdk=36 other non-Fold phones take it too, and hostSdk=37 keeps the regular set.
        assertNull(cos.first { it.id == Profiles.A35.id }.choice(Images.ID_FIND_X9U_IN_1105)?.takeIf { it.packageSetId == PackageSets.ID_X9U_IN_1105_A16 })
        assertEquals(PackageSets.ID_X9U_IN_1105_A16, Profiles.withColorOsOnA16(tester, hostSdk = 36).first { it.id == Profiles.A35.id }.choice(Images.ID_FIND_X9U_IN_1105)?.packageSetId)
        assertEquals(PackageSets.ID_X9U_IN_1105_SULTRA, Profiles.withColorOsOnA16(tester, hostSdk = 37).first { it.id == Profiles.A35.id }.choice(Images.ID_FIND_X9U_IN_1105)?.packageSetId)
        val image = Images.byId(Images.ID_FIND_X9U_IN_1105)
        assertTrue(Experimental.a17OnA16Pair(36, image, true, PackageSets.ID_X9U_IN_1105_A16))
        assertTrue(Experimental.a17OnA16Pair(36, image, true, PackageSets.ID_X9U_IN_1105_SULTRA))
        assertFalse(Experimental.a17OnA16Pair(36, image, false, PackageSets.ID_X9U_IN_1105_A16))
        for (t in listOf(a80, a85)) {
            val r = switch(s22Ultra, t, staged(p, Images.ID_FIND_X9U_IN_1105, PackageSets.ID_X9U_IN_1105_A16), true, cos)
            assertEquals(PackageSets.X9U_IN_1105_A16, r.set)
            val android = r.find(SwitchGates.ID_ANDROID)!!
            // 0.5.57: stable, no warning or tick.
            assertEquals(Level.OK to null, android.level to android.finding.reason)
            assertEquals(Level.OK, r.find(SwitchGates.ID_INSTALLD)!!.level)
            assertEquals(Level.OK, r.find(SwitchGates.ID_IMAGE)!!.level)
        }
        assertTrue(choice.tested)
    }

    /**
     * Evolution X on the S22s (0.5.57 testing APK, [Experimental.aospOnA16]): swaps to its One UI 8 set in place, untested;
     * the plain evox set is refused on such a phone; no other phone takes it.
     */
    @Test
    fun evoxOnS22UltraOnOneUi8() {
        val cos = Profiles.withColorOsOnA16(tester)
        val aosp = Profiles.withAospOnA16(cos)
        val p = aosp.first { it.id == Profiles.S_ULTRA_8450.id }
        val choice = p.choice(Images.ID_EVOX_GARNET)!!
        assertEquals(PackageSets.ID_EVOX_A16, choice.packageSetId)
        assertFalse(choice.tested)
        // Without the flag's step the S22 uses the regular evox set; other phones keep their choices.
        assertEquals(PackageSets.ID_EVOX, cos.first { it.id == Profiles.S_ULTRA_8450.id }.choice(Images.ID_EVOX_GARNET)?.packageSetId)
        assertEquals(cos.filter { it.id !in Profiles.COLOROS_A16_PROFILES }, aosp.filter { it.id !in Profiles.COLOROS_A16_PROFILES })
        assertTrue(Profiles.COLOROS_A16_PROFILES.all { id -> aosp.first { it.id == id }.let { !it.enabled || it.choice(Images.ID_EVOX_GARNET)?.packageSetId == PackageSets.ID_EVOX_A16 } })
        val image = Images.byId(Images.ID_EVOX_GARNET)
        assertTrue(Experimental.a17OnA16Pair(36, image, true, PackageSets.ID_EVOX_A16))
        assertTrue(Experimental.a17OnA16Pair(36, image, true, PackageSets.ID_EVOX))
        assertFalse(Experimental.a17OnA16Pair(36, image, false, PackageSets.ID_EVOX_A16))
        assertEquals(PackageSets.ID_EVOX_A16, Profiles.withAospOnA16(cos, hostSdk = 36).first { it.id == Profiles.A56.id }.choice(Images.ID_EVOX_GARNET)?.packageSetId)
        assertEquals(PackageSets.ID_EVOX, Profiles.withAospOnA16(cos, hostSdk = 37).first { it.id == Profiles.A56.id }.choice(Images.ID_EVOX_GARNET)?.packageSetId)
        for (t in listOf(a80, a85)) {
            val r = switch(s22Ultra, t, staged(p, Images.ID_EVOX_GARNET, PackageSets.ID_EVOX_A16), true, aosp)
            assertEquals(PackageSets.EVOX_A16, r.set)
            assertEquals(Level.OK, r.find(SwitchGates.ID_INSTALLD)!!.level)
            assertEquals(Level.OK, r.find(SwitchGates.ID_IMAGE)!!.level)
        }
    }

    /**
     * Nothing OS 5 on the S22s (0.5.59, pull request #416): swaps to its One UI 8 set in place, untested; the
     * plain nothing-a set is refused on such a phone; no other phone takes it.
     */
    @Test
    fun nothingOnS22OnOneUi8() {
        val cos = Profiles.withColorOsOnA16(tester)
        val nt = Profiles.withNothingOnA16(cos)
        val p = nt.first { it.id == Profiles.S_8450.id }
        val choice = p.choice(Images.ID_NOTHING_ASTEROIDS)!!
        assertEquals(PackageSets.ID_NOTHING_A_A16, choice.packageSetId)
        assertFalse(choice.tested)
        assertEquals(PackageSets.ID_NOTHING_A, cos.first { it.id == Profiles.S_8450.id }.choice(Images.ID_NOTHING_ASTEROIDS)?.packageSetId)
        assertEquals(cos.filter { it.id !in Profiles.COLOROS_A16_PROFILES }, nt.filter { it.id !in Profiles.COLOROS_A16_PROFILES })
        assertTrue(Profiles.COLOROS_A16_PROFILES.all { id -> nt.first { it.id == id }.let { !it.enabled || it.choice(Images.ID_NOTHING_ASTEROIDS)?.packageSetId == PackageSets.ID_NOTHING_A_A16 } })
        val image = Images.byId(Images.ID_NOTHING_ASTEROIDS)
        assertTrue(Experimental.a17OnA16Pair(36, image, true, PackageSets.ID_NOTHING_A_A16))
        assertTrue(Experimental.a17OnA16Pair(36, image, true, PackageSets.ID_NOTHING_A))
        assertFalse(Experimental.a17OnA16Pair(36, image, false, PackageSets.ID_NOTHING_A_A16))
        assertEquals(PackageSets.ID_NOTHING_A_A16, Profiles.withNothingOnA16(cos, hostSdk = 36).first { it.id == Profiles.A56.id }.choice(Images.ID_NOTHING_ASTEROIDS)?.packageSetId)
        assertEquals(PackageSets.ID_NOTHING_A, Profiles.withNothingOnA16(cos, hostSdk = 37).first { it.id == Profiles.A56.id }.choice(Images.ID_NOTHING_ASTEROIDS)?.packageSetId)
        for (t in listOf(a80, a85)) {
            val r = switch(s22Ultra, t, staged(nt.first { it.id == Profiles.S_ULTRA_8450.id }, Images.ID_NOTHING_ASTEROIDS, PackageSets.ID_NOTHING_A_A16), true, nt)
            assertEquals(PackageSets.NOTHING_A_A16, r.set)
            assertEquals(Level.OK, r.find(SwitchGates.ID_INSTALLD)!!.level)
            assertEquals(Level.OK, r.find(SwitchGates.ID_IMAGE)!!.level)
        }
    }

    /** The S22 Ultra on One UI 8.0 with One UI 9.5 staged: refused at Android version without the flag, OK in the tester build. */
    @Test
    fun s22UltraOnOneUi8() {
        val p = tester.first { it.id == Profiles.S_ULTRA_8450.id }
        val stage = staged(p, Images.ID_ONEUI95, PackageSets.ID_ONEUI95_A16)
        // Normal build: the Android gate refuses One UI 9.5 on SDK 36 without the experimental flag.
        val normal = switch(s22Ultra, a80, staged(Profiles.S_ULTRA_8450, Images.ID_ONEUI95, PackageSets.ID_ONEUI95), false, Profiles.STABLE)
        assertTrue(normal.blocked)
        assertEquals(SwitchGates.R_ANDROID_DIFFERS, normal.find(SwitchGates.ID_ANDROID)!!.finding.reason)
        // The tester build's profiles without the flag (cannot happen in an APK): the Android and installd gates refuse.
        val flagOff = switch(s22Ultra, a80, stage, false, tester)
        assertEquals(Level.BLOCK, flagOff.find(SwitchGates.ID_ANDROID)!!.level)
        assertEquals(Level.BLOCK, flagOff.find(SwitchGates.ID_INSTALLD)!!.level)
        // The tester build, One UI 8.0's and 8.5's tables.
        for (t in listOf(a80, a85)) {
            val r = switch(s22Ultra, t, stage, true, tester)
            assertEquals(Images.ONEUI95, r.image)
            assertEquals(PackageSets.ONEUI95_A16, r.set)
            val android = r.find(SwitchGates.ID_ANDROID)!!
            // 0.5.57: stable, no warning or tick.
            assertEquals(Level.OK to null, android.level to android.finding.reason)
            assertNull(android.ack)
            assertEquals(Level.OK, r.find(SwitchGates.ID_INSTALLD)!!.level)
            assertEquals(Level.OK, r.find(SwitchGates.ID_IMAGE)!!.level)
            assertFalse(r.toTick.map { it.id }.contains(SwitchGates.ID_ANDROID))
        }
        // OxygenOS 16 on the same phone is untouched by the flag.
        val oxygen = switch(s22Ultra, a80, staged(p, Images.ID_OXYGEN16, PackageSets.ID_OXYGEN16), true, tester)
        assertEquals(Level.OK, oxygen.find(SwitchGates.ID_ANDROID)!!.level)
        assertEquals(Level.OK, oxygen.find(SwitchGates.ID_INSTALLD)!!.level)
        // A phone on One UI 9 (SDK 37) runs One UI 9.5 as before: no experimental WARN.
        val s26u = Bundles.S26U
        val p26 = Profiles.resolve(s26u.facts, tester).profile!!
        val oneUi9 = switch(s26u.facts, a90, staged(p26, Images.ID_ONEUI95, PackageSets.ID_ONEUI95), true, tester)
        assertEquals(Level.OK, oneUi9.find(SwitchGates.ID_ANDROID)!!.level)
    }

    /** The Galaxy A56 on One UI 8.5: with a17OnA16 enabled, every Android 17 system passes the Android and installd gates. */
    @Test
    fun a56OnOneUi85() {
        val sdk37Only = listOf(Profiles.A56.copy(choices = Profiles.A56.choices.filter { Images.byId(it.imageId)!!.sdk == 37 }))
        val normal = switch(a56, a85, null, false, sdk37Only).find(SwitchGates.ID_ANDROID)!!.finding
        assertEquals(Level.BLOCK to SwitchGates.R_ANDROID_OLDER, normal.level to normal.reason)
        val nothing = switch(a56, a85, null, true, tester)
        assertEquals(Level.OK to null, nothing.find(SwitchGates.ID_ANDROID)!!.level to nothing.find(SwitchGates.ID_ANDROID)!!.finding.reason)
        assertEquals(Level.OK, nothing.find(SwitchGates.ID_INSTALLD)!!.level)
        // With the flag off, another Android 17 system staged is still refused with "choose another system".
        val colorOff = switch(a56, a85, staged(Profiles.A56, Profiles.A56.choices.first().imageId, Profiles.A56.choices.first().packageSetId), false, Profiles.STABLE)
        val androidOff = colorOff.find(SwitchGates.ID_ANDROID)!!.finding
        assertEquals(Level.BLOCK to SwitchGates.R_ANDROID_DIFFERS, androidOff.level to androidOff.reason)
        assertEquals(Level.BLOCK, colorOff.find(SwitchGates.ID_INSTALLD)!!.level)
        assertEquals(FixAction.CHOOSE_SYSTEM, Plain.of(androidOff, colorOff.image, Profiles.A56).action)
        // With a17OnA16 enabled, ColorOS 17 and every other Android 17 system on the A56 pass both Android and installd gates.
        val a56OnA16 = Profiles.withAospOnA16(
            Profiles.withNothingOnA16(Profiles.withColorOsOnA16(tester, hostSdk = 36), hostSdk = 36),
            hostSdk = 36,
        )
        val a56Profile = a56OnA16.first { it.id == Profiles.A56.id }
        for (choice in a56Profile.choices) {
            val r = switch(a56, a85, staged(a56Profile, choice.imageId, choice.packageSetId), true, a56OnA16)
            assertEquals(choice.imageId, Level.OK, r.find(SwitchGates.ID_ANDROID)!!.level)
            assertEquals(choice.imageId, Level.OK, r.find(SwitchGates.ID_INSTALLD)!!.level)
        }
    }

    @Test
    fun deviceReport() {
        val sdk37Only = listOf(Profiles.A56.copy(choices = Profiles.A56.choices.filter { Images.byId(it.imageId)!!.sdk == 37 }))
        val normal = CompatEvaluator.evaluate(a56, profiles = sdk37Only)
        assertEquals(Level.WARN, normal.findings.first { it.id == CompatEvaluator.ID_ANDROID_DIFFERS }.level)
        assertTrue(normal.findings.none { it.id == CompatEvaluator.ID_ANDROID_EXPERIMENTAL })
        val sdk37Tester = Profiles.withOneUi95OnA16(sdk37Only)
        val test = CompatEvaluator.evaluate(a56, profiles = sdk37Tester, a17OnA16 = true)
        assertEquals(Level.OK, test.findings.first { it.id == CompatEvaluator.ID_ANDROID_EXPERIMENTAL }.level)
        assertTrue(test.findings.none { it.id == CompatEvaluator.ID_ANDROID_DIFFERS })
        assertTrue(test.findings.none { it.id == "oneui-unseen" })
        // The tester build on a One UI 9 phone: as normal.
        val oneUi9 = CompatEvaluator.evaluate(Bundles.S26U.facts, profiles = tester, a17OnA16 = true)
        assertTrue(oneUi9.findings.none { it.id == CompatEvaluator.ID_ANDROID_EXPERIMENTAL })
    }
}
