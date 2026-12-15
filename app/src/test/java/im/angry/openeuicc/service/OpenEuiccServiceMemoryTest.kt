package im.angry.openeuicc.service

import android.content.ComponentName
import android.content.Intent
import android.telephony.TelephonyManager
import android.telephony.euicc.EuiccManager
import im.angry.openeuicc.core.EuiccChannel
import im.angry.openeuicc.core.EuiccChannelManager
import im.angry.openeuicc.testutil.MockEuiccChannel
import im.angry.openeuicc.testutil.MockEuiccChannelManager
import im.angry.openeuicc.testutil.MockLpa
import im.angry.openeuicc.testutil.TestOpenEuiccApplication
import im.angry.openeuicc.testutil.awaitMainLooper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import net.typeblog.lpac_jni.EuiccInfo2
import net.typeblog.lpac_jni.LocalProfileAssistant
import net.typeblog.lpac_jni.Version
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.UiccCardInfoBuilder
import org.robolectric.shadows.UiccPortInfoBuilder

@RunWith(RobolectricTestRunner::class)
@Config(application = TestOpenEuiccApplication::class)
class OpenEuiccServiceMemoryTest {
    companion object {
        const val INTERNAL_SLOT = 1
        const val REMOVABLE_SLOT = 0
        const val PORT = 0
        const val FREE_NVRAM_BYTES = 262144
    }

    private val app = RuntimeEnvironment.getApplication()
    private lateinit var channelManagerService: EuiccChannelManagerService
    private lateinit var service: OpenEuiccService

    private var availablePort = PORT
    private var euiccInfo2: EuiccInfo2? = sampleEuiccInfo2(FREE_NVRAM_BYTES)
    private var channelError: Throwable? = null

    private fun sampleEuiccInfo2(freeNvram: Int) = EuiccInfo2(
        sgp22Version = Version("2.2.0"),
        profileVersion = Version("2.2.0"),
        euiccFirmwareVersion = Version("1.0.0"),
        globalPlatformVersion = Version("2.3.0"),
        sasAccreditationNumber = "TEST-SAS",
        ppVersion = Version("1.0.0"),
        freeNvram = freeNvram,
        freeRam = 8192,
        euiccCiPKIdListForSigning = emptySet(),
        euiccCiPKIdListForVerification = emptySet(),
    )

    @Before
    fun setUp() {
        val baseLpa = MockLpa()
        val lpa = object : LocalProfileAssistant by baseLpa {
            override val euiccInfo2: EuiccInfo2?
                get() = this@OpenEuiccServiceMemoryTest.euiccInfo2
        }
        val baseChannel = MockEuiccChannel(INTERNAL_SLOT, PORT, lpa)
        val baseManager = MockEuiccChannelManager(baseChannel)
        val channelManager = object : EuiccChannelManager by baseManager {
            override suspend fun findFirstAvailablePort(physicalSlotId: Int): Int = availablePort

            override suspend fun <R> withEuiccChannel(
                physicalSlotId: Int,
                portId: Int,
                seId: EuiccChannel.SecureElementId,
                fn: suspend (EuiccChannel) -> R
            ): R {
                channelError?.let { throw it }
                return fn(MockEuiccChannel(physicalSlotId, portId, lpa))
            }
        }

        TestOpenEuiccApplication.mockEuiccChannelManager = channelManager
        channelManagerService =
            Robolectric.buildService(EuiccChannelManagerService::class.java).create().get()
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, EuiccChannelManagerService::class.java),
            channelManagerService.onBind(Intent())
        )
        shadowOf(app.getSystemService(TelephonyManager::class.java)).setUiccCardsInfo(
            listOf(
                UiccCardInfoBuilder.newBuilder()
                    .setIsEuicc(true)
                    .setIsRemovable(false)
                    .setPhysicalSlotIndex(INTERNAL_SLOT)
                    .setPorts(listOf(UiccPortInfoBuilder.newBuilder().setPortIndex(PORT).build()))
                    .build(),
                UiccCardInfoBuilder.newBuilder()
                    .setIsEuicc(true)
                    .setIsRemovable(true)
                    .setPhysicalSlotIndex(REMOVABLE_SLOT)
                    .setPorts(listOf(UiccPortInfoBuilder.newBuilder().setPortIndex(PORT).build()))
                    .build(),
            )
        )
        service = Robolectric.buildService(OpenEuiccService::class.java).create().get()
    }

    private fun <T> platformCall(call: OpenEuiccService.() -> T): T = runBlocking {
        val result = CoroutineScope(Dispatchers.IO).async { service.call() }
        awaitMainLooper(30_000) { result.isCompleted }
        result.await()
    }

    @Test
    fun `returns free NVRAM bytes from euiccInfo2`() {
        val memory = platformCall { onGetAvailableMemoryInBytes(INTERNAL_SLOT) }
        assertEquals(FREE_NVRAM_BYTES.toLong(), memory)
    }

    @Test
    fun `returns unavailable when euiccInfo2 is null`() {
        euiccInfo2 = null
        val memory = platformCall { onGetAvailableMemoryInBytes(INTERNAL_SLOT) }
        assertEquals(EuiccManager.EUICC_MEMORY_FIELD_UNAVAILABLE, memory)
    }

    @Test
    fun `returns unavailable for ignored or invalid slots`() {
        assertEquals(
            EuiccManager.EUICC_MEMORY_FIELD_UNAVAILABLE,
            platformCall { onGetAvailableMemoryInBytes(REMOVABLE_SLOT) }
        )
        assertEquals(
            EuiccManager.EUICC_MEMORY_FIELD_UNAVAILABLE,
            platformCall { onGetAvailableMemoryInBytes(-1) }
        )
        assertEquals(
            EuiccManager.EUICC_MEMORY_FIELD_UNAVAILABLE,
            platformCall { onGetAvailableMemoryInBytes(99) }
        )
    }

    @Test
    fun `returns unavailable when no port is available`() {
        availablePort = -1
        val memory = platformCall { onGetAvailableMemoryInBytes(INTERNAL_SLOT) }
        assertEquals(EuiccManager.EUICC_MEMORY_FIELD_UNAVAILABLE, memory)
    }

    @Test
    fun `returns unavailable when opening channel fails`() {
        channelError = EuiccChannelManager.EuiccChannelNotFoundException()
        val memory = platformCall { onGetAvailableMemoryInBytes(INTERNAL_SLOT) }
        assertEquals(EuiccManager.EUICC_MEMORY_FIELD_UNAVAILABLE, memory)
    }
}
