package org.watchchat.app

import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import android.widget.EditText
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[30])
class ConnectionUiTest {
    private lateinit var controller:org.robolectric.android.controller.ActivityController<MainActivity>
    private lateinit var activity:MainActivity
    @Before fun start() {
        android.provider.Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver,android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,0f)
        RuntimeEnvironment.getApplication().getSharedPreferences("connection",0).edit().clear().commit()
        controller=Robolectric.buildActivity(MainActivity::class.java).setup().visible();activity=controller.get()
    }
    @After fun stop() { controller.pause().stop().destroy() }
    private fun call(name:String) { MainActivity::class.java.getDeclaredMethod(name).apply { isAccessible=true }.invoke(activity) }
    private fun field(name:String)=MainActivity::class.java.getDeclaredField(name).apply { isAccessible=true }.get(activity)
    private fun texts(view:View=activity.window.decorView):List<String> {
        val own=if(view is TextView)listOf(view.text.toString()) else emptyList()
        return own+if(view is ViewGroup)(0 until view.childCount).flatMap { texts(view.getChildAt(it)) } else emptyList()
    }
    private fun editHints(view:View=activity.window.decorView):List<String> {
        if(view is EditText)return listOf(view.hint.toString())
        return if(view is ViewGroup)(0 until view.childCount).flatMap { editHints(view.getChildAt(it)) } else emptyList()
    }
    @Test fun desktopInternetSetupShowsAddressAndWaitsForConfirmation() {
        val setup = DesktopInternetSetup.parse(JSONObject()
            .put("requestId", "1".repeat(32)).put("computerId", "desktop")
            .put("computerName", "电脑发送").put("url", "example.test:8766")
            .put("pin", "a".repeat(64)).put("code", "0123456789").toString())
        MainActivity::class.java.getDeclaredMethod("internetConnectionPage",
            ComputerProfile::class.java, Boolean::class.javaPrimitiveType, DesktopInternetSetup::class.java)
            .apply { isAccessible = true }.invoke(activity, null, false, setup)
        val overlay = field("overlay") as View
        assertTrue(texts(overlay).containsAll(listOf("电脑发送", "example.test:8766", "配对并连接")))
        assertFalse(texts(overlay).contains("0123456789"))
        assertTrue(editHints(overlay).isEmpty())
        assertTrue(ComputerProfiles(activity.getSharedPreferences("connection", 0)).all().isEmpty())
        val screenFlag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        assertTrue(activity.window.attributes.flags and screenFlag != 0)
        call("closeOverlay")
        assertFalse(activity.window.attributes.flags and screenFlag != 0)
    }
    @Test fun internetConnectionRequiresHttpsAddressAndCodeWithoutExistingProfile() {
        call("computersPage")
        assertTrue(texts().containsAll(listOf("局域网扫描","外网连接")))
        assertFalse(texts().contains("手动连接"))
        assertTrue(click("外网连接"))
        assertEquals("internet-connect",field("mode"))
        val overlay = field("overlay") as View
        assertEquals(listOf("外网地址（可带端口）","外网配对码"),editHints(overlay))
        val address = requireNotNull(findEdit(overlay,"外网地址（可带端口）"))
        val code=requireNotNull(findEdit(overlay,"外网配对码"))
        assertEquals(android.text.InputType.TYPE_CLASS_NUMBER,code.inputType and android.text.InputType.TYPE_MASK_CLASS)
        assertTrue(code.transformationMethod is android.text.method.PasswordTransformationMethod)
        assertFalse(code.isSaveEnabled)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO,code.importantForAutofill)
        code.text.replace(0,0,"01234 56789")
        assertEquals("0123456789",code.text.toString())
        address.setText("http://203.0.113.5:24876")
        assertTrue(click("配对并连接"))
        assertTrue(texts(overlay).any { it.contains("外网域名或 IP") })
        code.text.clear()
        address.setText("203.0.113.5:24876")
        assertTrue(click("配对并连接"))
        assertTrue(texts(overlay).any { it.contains("10 位数字配对码") })
        activity.onBackPressed();assertEquals("computers",field("mode"))
    }
    @Test fun savedInternetConnectionShowsFailureWithoutChangingTheActiveMode() {
        val profiles=ComputerProfiles(activity.getSharedPreferences("connection",0))
        val lan=ComputerProfile("pc-saved","原电脑","https://192.0.2.3:8766","token","invalid-pin",
            tunnelUrl="https://203.0.113.5:24876")
        profiles.save(lan)
        call("computersPage")
        showConnectionSettings(lan)
        assertTrue(click("连接已配对的外网地址"))
        val overlay=field("overlay") as View
        assertEquals("internet-connect",field("mode"))
        assertTrue(editHints(overlay).isEmpty())
        assertTrue(texts(overlay).any { it.contains("证书指纹") })
        assertTrue(texts(overlay).contains("重试连接"))
        assertEquals(lan,profiles.active())
    }

    @Test fun changingASavedInternetAddressRequiresANewCode() {
        val profiles=ComputerProfiles(activity.getSharedPreferences("connection",0))
        val saved=ComputerProfile("pc-saved","电脑","https://192.0.2.3:8766","token","invalid-pin",
            tunnelUrl="https://203.0.113.5:24876")
        profiles.save(saved)
        call("computersPage")
        assertTrue(click("外网连接"))
        assertEquals("",findEdit(field("overlay") as View,"外网地址（可带端口）")?.text.toString())
        activity.onBackPressed()
        showConnectionSettings(saved)
        assertTrue(click("更改外网地址"))
        val overlay=field("overlay") as View
        assertEquals(saved.tunnelUrl,findEdit(overlay,"外网地址（可带端口）")?.text.toString())
        assertTrue(click("配对并连接"))
        assertTrue(texts(overlay).any { it.contains("10 位数字配对码") })
        assertEquals(saved,profiles.active())
    }

    private fun showConnectionSettings(profile:ComputerProfile) {
        MainActivity::class.java.getDeclaredMethod("connectionSettings",ComputerProfile::class.java)
            .apply { isAccessible=true }.invoke(activity,profile)
    }

    private fun findEdit(view: View, hint: String): EditText? {
        if (view is EditText && view.hint.toString() == hint) return view
        return if (view is ViewGroup) (0 until view.childCount).firstNotNullOfOrNull { findEdit(view.getChildAt(it),hint) } else null
    }
    private fun click(label: String, view: View = field("overlay") as View): Boolean {
        if (view is TextView && view.isClickable && view.text.toString() == label) return view.performClick()
        return view is ViewGroup && (0 until view.childCount).any { click(label,view.getChildAt(it)) }
    }
    @Test fun leavingForegroundReleasesDiscoveryAndNeverCreatesAComputer() {
        MainActivity::class.java.getDeclaredMethod("lanScanPage",String::class.java,String::class.java)
            .apply { isAccessible=true }.invoke(activity,null,null)
        assertEquals("lan-scan",field("mode"));assertNotNull(field("lanDiscovery"))
        controller.pause();assertNull(field("lanDiscovery"))
        assertTrue(ComputerProfiles(activity.getSharedPreferences("connection",0)).all().isEmpty())
        controller.resume()
    }
    @Test fun desktopLaunchOpensLanScanAndKeepsItsBackDestination() {
        call("computersPage")
        val computers=field("overlay")
        controller.newIntent(android.content.Intent("${activity.packageName}.SCAN_LAN"))
        assertEquals("lan-scan",field("mode"))
        activity.onBackPressed()
        assertSame(computers,field("overlay"))
    }

    @Test fun savedComputerSettingsAndLanScanHaveNoAddressForm() {
        val saved=ComputerProfile("pc-saved","电脑","https://192.168.1.3:8766","token","b".repeat(64))
        call("computersPage")
        showConnectionSettings(saved)
        assertFalse(texts(field("overlay") as View).contains("手动连接"))
        assertTrue(click("重新扫描局域网"))
        val overlay=field("overlay") as View
        assertEquals("lan-scan",field("mode"))
        assertTrue(editHints(overlay).isEmpty())
        assertFalse(texts(overlay).contains("手动连接"))
    }
    @Test fun refreshClearsPriorResultsWithoutReplacingTheScanPage() {
        val saved = ComputerProfile("pc-saved","已保存的电脑","https://192.168.1.3:8766","t".repeat(64),"b".repeat(64))
        ComputerProfiles(activity.getSharedPreferences("connection",0)).save(saved)
        MainActivity::class.java.getDeclaredMethod("lanScanPage",String::class.java,String::class.java)
            .apply { isAccessible=true }.invoke(activity,null,null)
        val overlay = field("overlay") as View
        val discovery = field("lanDiscovery") as LanDiscovery
        @Suppress("UNCHECKED_CAST")
        val found = LanDiscovery::class.java.getDeclaredField("found").apply { isAccessible=true }
            .get(discovery) as (ConnectionCandidate) -> Unit
        val candidate = ConnectionCandidate("pc-one","已发现的电脑","https://192.168.1.4:8766","a".repeat(64))
        found(ConnectionCandidate(saved.id,saved.name,"https://192.168.1.5:8766",saved.pin))
        found(candidate)
        assertEquals("lan-scan",field("mode"))
        val labels = listOf("${saved.name}\n192.168.1.5:8766", "${candidate.name}\n192.168.1.4:8766")
        assertTrue(texts(overlay).containsAll(labels))
        (field("restartLanScan") as Function0<*>).invoke()
        assertSame(overlay,field("overlay"))
        assertNotSame(discovery,field("lanDiscovery"))
        found(candidate)
        assertFalse(texts(overlay).any { it in labels })
    }
}
