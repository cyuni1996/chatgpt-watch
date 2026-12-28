package org.watchchat.app

import android.os.Looper
import android.os.SystemClock
import android.app.Dialog
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.json.JSONArray

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[30])
class MainActivityTest {
    private lateinit var controller: ActivityController<MainActivity>
    private lateinit var activity: MainActivity
    private fun call(name: String) { MainActivity::class.java.getDeclaredMethod(name).apply { isAccessible=true }.invoke(activity) }
    private fun value(name: String): Any?=MainActivity::class.java.getDeclaredField(name).apply { isAccessible=true }.get(activity)
    private fun set(name: String,value: Any) { MainActivity::class.java.getDeclaredField(name).apply { isAccessible=true }.set(activity,value) }

    @Before fun start() {
        android.provider.Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver,android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,0f)
        RuntimeEnvironment.getApplication().getSharedPreferences("connection",0).edit().clear().commit()
        controller=Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        activity=controller.get()
        shadowOf(Looper.getMainLooper()).idle()
        call("closeOverlay")
        layout()
    }
    @After fun stop() { controller.pause().stop().destroy() }
    private fun layout(size:Int=500) {
        val decor=activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(size,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(size,View.MeasureSpec.EXACTLY))
        decor.layout(0,0,size,size)
    }
    private fun swipe(left: Boolean, vertical: Boolean=false) {
        layout()
        val start=SystemClock.uptimeMillis()
        val x=if(left)380f else 100f
        val dx=if(left)-240f else 240f
        listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP).forEachIndexed { i,action ->
            val event=MotionEvent.obtain(start,start+i*100L,action,x+dx*i/2,210f+if(vertical)i*150 else 0,0)
            activity.dispatchTouchEvent(event); event.recycle()
        }
    }

    @Test fun watchUpdatesPageOffersAdbFallbackAndReturnsToSettings() {
        call("settingsPage")
        (value("overlay") as View).findViewWithTag<View>("settings-updates").performClick()
        assertEquals("updates", value("mode"))
        val page = value("overlay") as View
        assertNotNull(page.findViewWithTag<View>("update-primary"))
        val labels = ArrayList<View>()
        page.findViewsWithText(labels, "ADB", View.FIND_VIEWS_WITH_TEXT)
        assertFalse(labels.isEmpty())
        call("navigateBack")
        assertEquals("settings", value("mode"))
    }

    @Test fun installationRequiresPermissionAndOnlyGrantsReadAccessToUpdateCache() {
        val updater = value("updater") as WatchUpdater
        // Robolectric uses the host filesystem. FileProvider expects Android's '/' after the root.
        val apk = object : java.io.File(activity.cacheDir, "updates/test.apk") {
            override fun getCanonicalPath() = parentFile!!.canonicalPath + "/" + name
        }
        apk.parentFile!!.mkdirs()
        apk.writeText("verified")
        val manager = shadowOf(activity.packageManager)
        manager.setCanRequestPackageInstalls(false)
        val permission = updater.installIntent(apk)
        assertEquals(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, permission.action)
        assertEquals("package:${activity.packageName}", permission.dataString)
        manager.setCanRequestPackageInstalls(true)
        val intent = updater.installIntent(apk)
        assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
        assertEquals("application/vnd.android.package-archive", intent.type)
        assertEquals(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        assertEquals("content://${activity.packageName}.updates/updates/test.apk", intent.dataString)
        assertThrows(IllegalArgumentException::class.java) { updater.installIntent(activity.cacheDir.resolve("other.apk")) }
    }

    @Test fun aboutShowsMaintainerAndMitAndReturnsToSettings() {
        call("settingsPage")
        (value("overlay") as View).findViewWithTag<View>("settings-about").performClick()
        assertEquals("about", value("mode"))
        val labels = ArrayList<View>()
        (value("overlay") as View).findViewsWithText(labels, BuildConfig.WATCHCHAT_AUTHOR, View.FIND_VIEWS_WITH_TEXT)
        assertFalse(labels.isEmpty())
        labels.clear()
        (value("overlay") as View).findViewsWithText(labels, "MIT", View.FIND_VIEWS_WITH_TEXT)
        assertFalse(labels.isEmpty())
        val license = activity.assets.open("LICENSE").bufferedReader().use { it.readText() }
        assertTrue(license.contains("Permission is hereby granted"))
        assertTrue(license.contains("chatgpt-watch contributors"))
        call("navigateBack")
        assertEquals("settings", value("mode"))
    }

    @Test fun imageAppearsBetweenTextBlocksWithoutTappingAndCanBeEnlarged() {
        val png=activity.resources.openRawResource(R.drawable.dragon_portrait).use { it.readBytes() }
        val requested=CountDownLatch(1)
        val transport=OkHttpClient.Builder().addInterceptor { chain ->
            val request=chain.request()
            assertEquals("/api/chat/image",request.url.encodedPath)
            requested.countDown()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(png.toResponseBody()).build()
        }.build()
        (value("ui") as android.os.Handler).removeCallbacks(value("poll") as Runnable)
        set("client",BridgeClient("https://watch.invalid","test","0".repeat(64),transport))
        set("sessionId","test-chat")
        val image=JSONObject().put("id","preview").put("label","测试图")
        val before="这是预览 😀"
        val after="个人记录服务拒绝读取"
        val position=JSONObject().put("imageIndex",0).put("offset",before.codePointCount(0,before.length)+2)
        val message=JSONObject().put("id","message").put("role","assistant").put("text","$before\n\n\n\n$after")
            .put("images",JSONArray().put(image))
            .put("imagePositions",JSONArray().put(position))
        set("state",JSONObject().put("messages",JSONArray().put(message)))
        MainActivity::class.java.getDeclaredMethod("updateMessages",Boolean::class.javaPrimitiveType,Boolean::class.javaPrimitiveType)
            .apply { isAccessible=true }.invoke(activity,true,false)
        layout()
        shadowOf(Looper.getMainLooper()).idleFor(32,TimeUnit.MILLISECONDS)
        assertTrue("Visible image did not start loading",requested.await(2,TimeUnit.SECONDS))
        val matching=ArrayList<View>()
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(2)
        while(matching.isEmpty() && System.nanoTime()<deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(32,TimeUnit.MILLISECONDS)
            (value("chat") as View).findViewsWithText(matching,"放大图片：测试图",View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            if(matching.isEmpty())Thread.yield()
        }
        val preview=matching.single() as ImageView
        assertEquals(View.VISIBLE,preview.visibility)
        assertNotNull(preview.drawable)
        val frame=preview.parent as View
        val content=frame.parent as ViewGroup
        assertEquals(3,content.childCount)
        assertEquals(before,(content.getChildAt(0) as TextView).text.toString())
        assertSame(frame,content.getChildAt(1))
        assertEquals(after,(content.getChildAt(2) as TextView).text.toString())
        assertTrue(preview.performClick())
        assertEquals("chat-image",value("mode"))
    }

    @Test fun stopReadAloudDismissesTheDialogAndCancelsPendingAudio() {
        val requested = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val releaseResponse = CountDownLatch(1)
        val transport = OkHttpClient.Builder()
            .eventListener(object : okhttp3.EventListener() {
                override fun canceled(call: okhttp3.Call) { cancelled.countDown() }
            })
            .addInterceptor { chain ->
                assertEquals("/api/speak", chain.request().url.encodedPath)
                requested.countDown()
                check(releaseResponse.await(3, TimeUnit.SECONDS))
                throw java.io.IOException("Synthetic read cancelled")
            }.build()
        (value("ui") as android.os.Handler).removeCallbacks(value("poll") as Runnable)
        set("client", BridgeClient("https://watch.invalid", "test", "0".repeat(64), transport))
        val speak = MainActivity::class.java.getDeclaredMethod("speak", String::class.java)
            .apply { isAccessible = true }
        try {
            speak.invoke(activity, "test-reply")
            assertTrue(requested.await(2, TimeUnit.SECONDS))
            val dialog = value("speechDialog") as Dialog
            assertTrue(dialog.isShowing)
            assertEquals("正在准备朗读…", (value("speechStatus") as TextView).text)
            val views = ArrayList<View>()
            dialog.window!!.decorView.findViewsWithText(views, "停止朗读", View.FIND_VIEWS_WITH_TEXT)
            assertTrue(views.single().performClick())
            assertTrue(cancelled.await(2, TimeUnit.SECONDS))
            assertFalse(dialog.isShowing)
            assertNull(value("speechPlayback"))
            assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } finally {
            releaseResponse.countDown()
        }
    }

    @Test fun leftThenRightSwipeReturnOnePageAndRootSwipeExits() {
        call("settingsPage"); val settings=value("overlay")
        call("inputHelp"); assertEquals("input-help",value("mode"))
        swipe(left=true)
        assertEquals("settings",value("mode")); assertSame(settings,value("overlay"))
        assertFalse(activity.isFinishing)
        swipe(left=false)
        assertEquals("chat",value("mode")); assertFalse(activity.isFinishing)
        swipe(left=true)
        assertTrue(activity.isFinishing)
    }

    @Test fun watchControlKeepsTheComputerAndBackgroundSwitchesIndependent() {
        val prefs = activity.getSharedPreferences("connection", 0)
        val store = ComputerProfiles(prefs)
        val profile = ComputerProfile("test-pc", "测试电脑", "http://127.0.0.1:1", "test", "a".repeat(64))
        store.save(profile)
        call("watchControlPage")
        val scroll = value("activeScroll") as WatchScrollView
        val list = scroll.getChildAt(0) as ViewGroup
        val textViews = (0 until list.childCount).mapNotNull { list.getChildAt(it) as? TextView }
        val main = textViews.filterIsInstance<android.widget.Switch>().single { it.text == "允许此电脑控制" }
        val background = textViews.filterIsInstance<android.widget.Switch>().single { it.text == "允许后台控制" }
        val accessibilityStatus = list.findViewWithTag<View>("watch-accessibility-status")
        assertEquals(View.GONE, accessibilityStatus.visibility)
        background.performClick()
        assertTrue(prefs.getBoolean(WatchControl.BACKGROUND_PREFERENCE, false))
        assertFalse(main.isChecked)
        main.performClick()
        assertTrue(prefs.getBoolean(store.stateKey("watchControl:${profile.pin}", profile.id), false))
        assertEquals(View.VISIBLE, accessibilityStatus.visibility)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertTrue(background.isChecked)
        main.performClick()
        assertEquals(View.GONE, accessibilityStatus.visibility)
        assertTrue(prefs.getBoolean(WatchControl.BACKGROUND_PREFERENCE, false))
    }

    @Test fun backKeyAndHeaderUseSameStackAndPageRefreshDoesNotDuplicateIt() {
        call("settingsPage"); call("settingsPage"); call("inputHelp")
        activity.onBackPressed()
        assertEquals("settings",value("mode"))
        val panel=value("overlay") as ViewGroup
        fun find(view: View): View? {
            if(view.contentDescription=="返回上一页")return view
            if(view is ViewGroup)for(i in 0 until view.childCount)find(view.getChildAt(i))?.let { return it }
            return null
        }
        assertTrue(find(panel)!!.performClick())
        assertEquals("chat",value("mode")); assertFalse(activity.isFinishing)
        activity.onBackPressed(); assertTrue(activity.isFinishing)
    }

    @Test fun mostlyVerticalDragDoesNotNavigate() {
        call("settingsPage"); call("inputHelp")
        swipe(left=true,vertical=true)
        assertEquals("input-help",value("mode")); assertFalse(activity.isFinishing)
    }

    @Test fun lateWorkerResultAfterPauseAndResumeCannotTouchUiOrWakeScreen() {
        val entered=CountDownLatch(1); val release=CountDownLatch(1); val posted=CountDownLatch(1)
        var called=false
        val job: () -> Unit = {
            entered.countDown()
            while(release.count>0)try { release.await() } catch(_:InterruptedException) {}
            val callback: () -> Unit = { called=true; set("voiceBusy",true); call("updateControls") }
            MainActivity::class.java.getDeclaredMethod("postResult",kotlin.jvm.functions.Function0::class.java)
                .apply { isAccessible=true }.invoke(activity,callback)
            posted.countDown()
        }
        MainActivity::class.java.getDeclaredMethod("work",kotlin.jvm.functions.Function0::class.java)
            .apply { isAccessible=true }.invoke(activity,job)
        assertTrue(entered.await(2,TimeUnit.SECONDS))
        controller.pause().stop().start().resume().visible()
        release.countDown(); assertTrue(posted.await(2,TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(called)
        assertEquals(0,activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    @Test fun computerSwitchRestoresItsDraftAndRejectsTheOldComputersLateResult() {
        val store=ComputerProfiles(activity.getSharedPreferences("connection",0))
        val a=ComputerProfile("pc-a","A","https://a.invalid","token-a","a".repeat(64))
        val b=ComputerProfile("pc-b","B","https://b.invalid","token-b","b".repeat(64))
        store.save(b);store.putState("sessionId","same-id");store.putState("draft:same-id","B draft")
        store.save(a);store.putState("sessionId","same-id")
        set("sessionId","same-id")
        (value("input") as android.widget.EditText).setText("A draft")
        val entered=CountDownLatch(1);val release=CountDownLatch(1);val posted=CountDownLatch(1)
        val oldJob: () -> Unit = {
            entered.countDown()
            while(release.count>0)try { release.await() } catch(_:InterruptedException) {}
            val callback: () -> Unit = { (value("input") as android.widget.EditText).setText("old computer result") }
            MainActivity::class.java.getDeclaredMethod("postResult",kotlin.jvm.functions.Function0::class.java)
                .apply { isAccessible=true }.invoke(activity,callback)
            posted.countDown()
        }
        MainActivity::class.java.getDeclaredMethod("work",kotlin.jvm.functions.Function0::class.java)
            .apply { isAccessible=true }.invoke(activity,oldJob)
        assertTrue(entered.await(2,TimeUnit.SECONDS))
        // Prevent real I/O; resume the UI after the switch so generation isolation is tested.
        set("resumed",false)
        MainActivity::class.java.getDeclaredMethod("connectComputer",ComputerProfile::class.java)
            .apply { isAccessible=true }.invoke(activity,b)
        set("resumed",true);release.countDown();assertTrue(posted.await(2,TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("B draft",(value("input") as android.widget.EditText).text.toString())
        assertEquals("A draft",prefsState(store,a.id,"draft:same-id"))
        assertEquals("B draft",store.getState("draft:same-id"))
    }
    private fun prefsState(store: ComputerProfiles,id: String,key: String): String?=
        activity.getSharedPreferences("connection",0).getString(store.stateKey(key,id),null)

    @Test fun sendPositionTogglesToStopWithoutAnExtraControlRow() {
        set("client",BridgeClient("https://watch.invalid","test","0".repeat(64)))
        val input=value("input") as android.widget.EditText
        input.setText("next question")
        set("state",JSONObject().put("connected",true).put("busy",false))
        call("updateControls")
        val button=value("send") as GlyphButton
        assertEquals("send",button.glyph);assertTrue(button.isEnabled)
        set("state",JSONObject().put("connected",true).put("busy",true).put("canInterrupt",true))
        call("updateControls")
        assertEquals("stop",button.glyph);assertEquals("停止本次回复",button.contentDescription)
        assertTrue(button.isEnabled)
        fun hasSeparateStop(view: View): Boolean {
            if(view is android.widget.TextView && view.text.toString()=="停止回复")return true
            return view is ViewGroup && (0 until view.childCount).any { hasSeparateStop(view.getChildAt(it)) }
        }
        assertFalse(hasSeparateStop(activity.window.decorView))
        set("state",JSONObject().put("connected",true).put("busy",false));call("updateControls")
        assertEquals("send",button.glyph);assertEquals("next question",input.text.toString())
    }

    @Test fun headerPullDownOpensCompanionAndChatBodyDragKeepsScrolling() {
        fun down(y: Float) {
            layout()
            val time=SystemClock.uptimeMillis()
            listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP).forEachIndexed { i,action ->
                val event=MotionEvent.obtain(time,time+i*100L,action,250f,y+i*80f,0)
                activity.dispatchTouchEvent(event);event.recycle()
            }
        }
        down(40f);assertEquals("companion",value("mode"))
        activity.onBackPressed();assertEquals("chat",value("mode"))
        val header=android.graphics.Rect();(value("headerTitles") as View).getGlobalVisibleRect(header)
        down((header.bottom-4).toFloat());assertEquals("companion",value("mode"))
        activity.onBackPressed();assertEquals("chat",value("mode"))
        down(210f);assertEquals("chat",value("mode"));assertFalse(activity.isFinishing)
    }

    @Test fun dismissingPendingChoiceRemovesItsPanelAndKeepsItAvailableFromChatDetails() {
        set("client",BridgeClient("https://watch.invalid","test","0".repeat(64)))
        val item=JSONObject().put("token","a".repeat(64)).put("title","请选择回复")
            .put("questions",JSONArray()).put("actions",JSONArray())
        val pending=JSONObject().put("connected",true).put("approvals",JSONArray().put(item))
        set("state",pending)
        val root=value("root") as ViewGroup
        val chatLayers=root.childCount
        call("updateControls");shadowOf(Looper.getMainLooper()).idle()
        val question=value("overlay") as View
        assertSame(root,question.parent)
        assertEquals(chatLayers+1,root.childCount)
        assertEquals("approval",value("mode"))
        fun all(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList())
        assertTrue(all(question).first { it.contentDescription=="返回上一页" }.performClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(question.parent);assertNull(value("overlay"))
        assertEquals(chatLayers,root.childCount)
        assertEquals("chat",value("mode"))
        assertEquals(1,pending.getJSONArray("approvals").length())

        controller.pause();controller.resume()
        set("state",JSONObject().put("approvals",JSONArray()));call("updateControls")
        set("state",pending);call("updateControls");shadowOf(Looper.getMainLooper()).idle()
        assertNull(value("overlay"))
        assertTrue((value("headerTitles") as View).performClick())
        assertEquals("context",value("mode"))
        val details=value("overlay") as View
        all(details).filterIsInstance<android.widget.TextView>().first { it.text.toString()=="待确认操作" }.performClick()
        val reopened=value("overlay") as View
        assertSame(root,reopened.parent)
        pending.getJSONArray("approvals").put(JSONObject(item.toString()).put("token","b".repeat(64)))
        call("updateControls")
        swipe(left=true)
        assertNull(reopened.parent)
        assertSame(details,value("overlay"))
        assertEquals("context",value("mode"))
        activity.onBackPressed();shadowOf(Looper.getMainLooper()).idle()
        assertNull(value("overlay"));assertEquals(chatLayers,root.childCount)
        pending.getJSONArray("approvals").put(JSONObject(item.toString()).put("token","c".repeat(64)))
        call("updateControls");shadowOf(Looper.getMainLooper()).idle()
        assertEquals("c".repeat(64),value("openApprovalToken"))
    }
    @Test fun newChatFirstOpensProjectPickerWithoutSwitchingTheCurrentDraft() {
        set("sessionId","original-draft")
        (value("input") as android.widget.EditText).setText("keep my draft")
        call("newChat")
        assertEquals("projects",value("mode"))
        assertEquals("original-draft",value("sessionId"))
        assertEquals("keep my draft",(value("input") as android.widget.EditText).text.toString())
    }

    @Test fun projectPickerResumesAfterCancelledLoadWithoutDuplicatingNavigation() {
        call("settingsPage");call("newChat")
        val depth=(value("panelHistory") as java.util.ArrayDeque<*>).size
        controller.pause().stop().start().resume().visible()
        assertEquals("projects",value("mode"))
        assertEquals(depth,(value("panelHistory") as java.util.ArrayDeque<*>).size)
        assertTrue(value("projectPickerCreatesChat") as Boolean)
    }

    @Test fun nullThreadIdDraftKeepsItsProjectPickerAndCompactContextRow() {
        set("state",JSONObject().put("threadId",JSONObject.NULL).put("projectName","Sample Watch").put("connected",true))
        call("updateControls")
        val chip=value("projectText") as android.widget.TextView
        assertEquals("Sample Watch ⌄",chip.text.toString())
        assertNull(chip.parent);assertTrue((value("modelText") as View).isAttachedToWindow)
        (value("headerTitles") as View).performClick()
        assertEquals("context",value("mode"))
        (value("projectText") as View).performClick()
        assertEquals("projects",value("mode"))
    }

    @Test fun drawerGroupsProjectsDisplaysStatesAndExpandsEachProjectIndependently() {
        call("openDrawer")
        set("drawerLoading",false)
        set("drawerProjects",JSONArray().put(JSONObject().put("id","p").put("name","Sample Watch")))
        val items=JSONArray()
        listOf("running" to "运行中","waiting" to "等你回复","unread" to "有新回复","idle" to "空闲").forEachIndexed { i,pair ->
            items.put(JSONObject().put("threadId","t$i").put("title","chat$i").put("projectId","p").put("projectName","Sample Watch").put("status",pair.first).put("statusLabel",pair.second))
        }
        items.put(JSONObject().put("threadId","other").put("title","other chat").put("projectId",JSONObject.NULL).put("statusLabel","空闲"))
        set("drawerItems",items);call("drawDrawerRows")
        fun descendants(view:View):List<View> = listOf(view)+(if(view is ViewGroup)(0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList())
        fun views()=descendants(value("drawerRows") as View)
        fun texts()=views().filterIsInstance<android.widget.TextView>().map { it.text.toString() }
        assertTrue(views().any { it.contentDescription=="项目分组：Sample Watch" })
        assertTrue(views().any { it.contentDescription=="项目分组：其他聊天" })
        assertTrue(texts().containsAll(listOf("运行中","等你回复","有新回复")))
        assertFalse(texts().contains("chat3"))
        views().filterIsInstance<android.widget.TextView>().first { it.text.toString().startsWith("展开 Sample Watch") }.performClick()
        assertTrue(texts().contains("chat3"))
        assertTrue(texts().contains("other chat"))
    }

    @Test fun openingDrawerRevealsAndCentersTheCurrentChatBelowCollapsedRows() {
        set("state",JSONObject().put("threadId","active"))
        set("resumed",false)
        call("openDrawer")
        set("resumed",true)
        set("drawerLoading",false)
        val projects=JSONArray()
        val items=JSONArray()
        repeat(6) { group ->
            projects.put(JSONObject().put("id","p$group").put("name","Project $group"))
            repeat(6) { item ->
                val id=if(group==4 && item==5)"active" else "t-$group-$item"
                items.put(JSONObject().put("threadId",id).put("title",id).put("projectId","p$group"))
            }
        }
        set("drawerProjects",projects);set("drawerItems",items);call("drawDrawerRows")
        val scroll=value("drawerScroll") as WatchScrollView
        val row=scroll.findViewWithTag<View>("drawer-current")
        assertTrue(row.isClickable);assertTrue(row.isSelected)
        assertEquals("当前会话",row.stateDescription)
        call("locateCurrentDrawerRow");layout();shadowOf(Looper.getMainLooper()).idle()
        assertTrue("row=${row.top}, viewport=${scroll.height}, range=${scroll.range()}",scroll.scrollY>0)
        assertTrue(row.top>=scroll.scrollY)
        assertTrue(row.bottom<=scroll.scrollY+scroll.height)
        val atOpen=scroll.scrollY
        scroll.rotary(1f)
        assertTrue(scroll.scrollY<atOpen)
        assertEquals("drawer",value("mode"))
        row.performClick()
        assertEquals("chat",value("mode"))
    }

    @Test @Config(qualifiers="w240dp-h240dp-round-mdpi")
    fun realHeaderBoundsAndPanelsUseTheFullDisplayWithSafeButtons() {
        fun measured() {
            val decor=activity.window.decorView
            decor.measure(View.MeasureSpec.makeMeasureSpec(240,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(240,View.MeasureSpec.EXACTLY));decor.layout(0,0,240,240)
        }
        fun all(view:View):List<View> = listOf(view)+(if(view is ViewGroup)(0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList())
        fun check(label:String) {
            val view=all(activity.window.decorView).first { it.contentDescription==label }
            val pos=IntArray(2);view.getLocationOnScreen(pos)
            val cx=pos[0]+view.width/2f;val cy=pos[1]+view.height/2f
            assertTrue("$label circle",kotlin.math.sqrt((cx-120)*(cx-120)+(cy-120)*(cy-120))+view.width/2f<=117)
            assertTrue(view.width>=36);assertTrue(view.height>=36)
        }
        measured();check("打开历史对话");check("设置")
        call("openDrawer");measured()
        val overlay=value("overlay") as ViewGroup
        assertEquals(240,overlay.width);assertEquals(240,overlay.height)
        assertEquals(240,overlay.getChildAt(0).width)
        check("关闭历史对话");check("新建对话");check("搜索聊天")
        call("settingsPage");measured();check("返回上一页")
    }

    @Test fun appearanceChangesPersistWithoutChangingComputerSessionOrDraft() {
        val prefs=activity.getSharedPreferences("connection",0)
        prefs.edit().putString("activeComputer","keep-computer").commit()
        set("sessionId","keep-chat")
        val input=value("input") as android.widget.EditText;input.setText("keep this draft")
        call("appearancePage")
        fun all(view:View):List<View> = listOf(view)+(if(view is ViewGroup)(0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList())
        val background = all(value("overlay") as View).first { it.contentDescription == "聊天背景，龙娘插画" }
        assertTrue(background.performClick())
        assertTrue(panelLabels().single { it.text == "纯净阅读" }.performClick())
        assertTrue(prefs.getBoolean("ui.quietBackground",false))
        assertEquals("keep-chat",value("sessionId"));assertEquals("keep this draft",input.text.toString())
        assertEquals("keep-computer",prefs.getString("activeComputer",null))
        call("settingsPage");call("appearancePage")
        assertTrue(all(value("overlay") as View).filterIsInstance<android.widget.TextView>().any { it.text.toString()=="纯净阅读" })
    }

    @Test fun drawerSearchOnlyUsesExtraRowWhenExpandedAndClosingClearsFilter() {
        call("openDrawer")
        val field=value("search") as android.widget.EditText
        assertEquals(View.GONE,field.visibility)
        fun all(view:View):List<View> = listOf(view)+(if(view is ViewGroup)(0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList())
        val button=all(value("overlay") as View).first { it.contentDescription=="搜索聊天" }
        button.performClick();assertEquals(View.VISIBLE,field.visibility)
        field.setText("test filter")
        button.performClick();assertEquals(View.GONE,field.visibility)
        assertEquals("",value("drawerQuery"))
    }

    @Test @Config(qualifiers="w240dp-h240dp-round-mdpi")
    fun compactChatGivesSpaceBackAndProjectModelRemainReachable() {
        val decor=activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(240,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(240,View.MeasureSpec.EXACTLY));decor.layout(0,0,240,240)
        val messages=value("chatScroll") as View
        assertEquals(101,messages.height)
        assertTrue((value("modelText") as View).isAttachedToWindow)
        assertNull((value("projectText") as View).parent)
        val field=value("input") as android.widget.EditText;field.setText("keep my draft")
        (value("headerTitles") as View).performClick();assertEquals("context",value("mode"))
        assertTrue((value("modelText") as View).isAttachedToWindow)
        assertTrue((value("projectText") as View).isAttachedToWindow)
        (value("modelText") as View).performClick();assertEquals("models",value("mode"))
        activity.onBackPressed();assertEquals("context",value("mode"))
        activity.onBackPressed();assertEquals("chat",value("mode"))
        assertEquals("keep my draft",field.text.toString())
    }

    @Test fun chatHasNoDarkScrollFadeAndKeepsTheExpandedViewport() {
        assertFalse((value("chatScroll") as android.widget.ScrollView).isVerticalFadingEdgeEnabled)
    }

    @Test fun settingsAndNestedPagesNeverDrawBlackFadingEdges() {
        fun all(view:View):List<View> = listOf(view)+(if(view is ViewGroup)(0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList())
        for(page in listOf("settingsPage","appearancePage","computersPage","inputHelp","openDrawer")) {
            call(page)
            val scrolls=all(value("overlay") as View).filterIsInstance<android.widget.ScrollView>()
            assertTrue("$page must exercise a scrolling panel",scrolls.isNotEmpty())
            for(scroll in scrolls) {
                assertFalse("$page bottom stripe",scroll.isVerticalFadingEdgeEnabled)
                assertFalse("$page side stripe",scroll.isHorizontalFadingEdgeEnabled)
                assertEquals(View.OVER_SCROLL_NEVER,scroll.overScrollMode)
            }
        }
    }

    @Test @Config(qualifiers="w240dp-h240dp-round-mdpi")
    fun panelViewportReachesTheScreenBottomButKeepsFixedActionsSeparate() {
        fun measure() {
            val decor=activity.window.decorView
            decor.measure(View.MeasureSpec.makeMeasureSpec(240,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(240,View.MeasureSpec.EXACTLY));decor.layout(0,0,240,240)
        }
        call("settingsPage");measure()
        var page=(value("overlay") as ViewGroup).getChildAt(0) as ViewGroup
        val scroll=page.getChildAt(page.childCount-1) as android.widget.ScrollView
        assertEquals("No rectangular cut above the circular screen edge",page.height,scroll.bottom)
        assertEquals(0,page.paddingBottom)
        assertTrue(scroll.paddingBottom>=48)
        call("drawModels");measure()
        page=(value("overlay") as ViewGroup).getChildAt(0) as ViewGroup
        val save=page.getChildAt(page.childCount-1)
        val modelScroll=page.getChildAt(page.childCount-2) as android.widget.ScrollView
        assertTrue("Scrolling models must not cover Save",modelScroll.bottom<=save.top)
        assertTrue(save.bottom<=page.height-page.paddingBottom)
    }

    @Test @Config(qualifiers="w240dp-h240dp-round-mdpi")
    fun settingsCanScrollFromOverTheChatInputToTheVersionFooter() {
        call("settingsPage")
        val decor=activity.window.decorView
        val size=View.MeasureSpec.makeMeasureSpec(240,View.MeasureSpec.EXACTLY)
        decor.measure(size,size)
        decor.layout(0,0,240,240)
        val scroll=value("activeScroll") as WatchScrollView
        val inputBounds=Rect()
        assertTrue((value("input") as View).getGlobalVisibleRect(inputBounds))
        assertTrue(scroll.canScrollVertically(1))
        val start=SystemClock.uptimeMillis()
        val from=inputBounds.centerY().toFloat()
        val to=scroll.top+12f
        val actions=listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_MOVE,MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP)
        actions.forEachIndexed { index, action ->
            val event=MotionEvent.obtain(start,start+index*100L,action,
                inputBounds.centerX().toFloat(),from+(to-from)*index/actions.lastIndex,0)
            activity.dispatchTouchEvent(event)
            event.recycle()
        }
        assertTrue("The hidden chat input must not cancel the settings drag",scroll.scrollY>0)
        scroll.scrollTo(0,scroll.range())
        assertFalse(scroll.canScrollVertically(1))
        val list=scroll.getChildAt(0) as ViewGroup
        assertTrue((0 until list.childCount).any { list.getChildAt(it).contentDescription?.startsWith("设备控制，") == true })
        val footer=list.getChildAt(list.childCount-1) as android.widget.TextView
        val version=activity.packageManager.getPackageInfo(activity.packageName,0).versionName.orEmpty()
        assertEquals("WatchChat $version".trimEnd(),footer.text.toString())
        val bounds=Rect()
        assertTrue(footer.getGlobalVisibleRect(bounds))
        assertTrue(bounds.bottom<=240)
    }

    private fun panelLabels(view:View=value("overlay") as View):List<android.widget.TextView> =
        if(view is ViewGroup)(0 until view.childCount).flatMap { panelLabels(view.getChildAt(it)) }
        else listOfNotNull(view as? android.widget.TextView)

    @Test @Config(qualifiers="w240dp-h240dp-round-mdpi")
    fun displayToggleKeepsTheBottomAndTheSameButton() {
        call("appearancePage");layout(240)
        val page=value("overlay")
        val scroll=value("activeScroll") as WatchScrollView
        scroll.scrollToEnd()
        val offset=scroll.scrollY
        assertTrue(offset>0)
        val toggle=panelLabels().filterIsInstance<android.widget.Switch>().single { it.text == "触感反馈" }
        assertTrue(toggle.isChecked)
        toggle.performClick();layout(240)
        assertSame(page,value("overlay"))
        assertSame(scroll,value("activeScroll"))
        assertEquals(offset,scroll.scrollY)
        assertFalse(toggle.isChecked)
        assertFalse(activity.getSharedPreferences("connection",0).getBoolean("ui.haptics",true))
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,(value("chatPage") as View).importantForAccessibility)
        activity.onBackPressed()
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO,(value("chatPage") as View).importantForAccessibility)
    }

    @Test fun settingsCategoriesRouteToTheExpectedControlsAndRefreshSummaryOnReturn() {
        call("settingsPage")
        val home = value("overlay")
        val overview = (value("activeScroll") as WatchScrollView).getChildAt(0) as ViewGroup
        val speech = overview.findViewWithTag<View>("settings-speech")
        assertEquals("语音朗读，自动朗读已关闭", speech.contentDescription)
        assertTrue(speech.performClick())
        assertEquals("speech-settings", value("mode"))
        val automatic = panelLabels().filterIsInstance<android.widget.Switch>().single { it.text == "自动朗读" }
        automatic.performClick()
        activity.onBackPressed()
        assertSame(home, value("overlay"))
        assertEquals("语音朗读，自动朗读已开启", speech.contentDescription)

        assertTrue(overview.findViewWithTag<View>("settings-control").performClick())
        assertEquals("watch-control", value("mode"))
        assertFalse(panelLabels().any { it.text == "息屏实时连接" })
        activity.onBackPressed()
        assertTrue(overview.findViewWithTag<View>("settings-background").performClick())
        assertEquals("background-connection", value("mode"))
        assertTrue(panelLabels().filterIsInstance<android.widget.Switch>().any { it.text == "息屏实时连接" })
    }

    @Test fun appearancePickersPreserveTheParentPanelAndShowTheCurrentValue() {
        call("settingsPage");call("appearancePage")
        val page = value("overlay")
        val list = (value("activeScroll") as WatchScrollView).getChildAt(0) as ViewGroup
        val background = list.getChildAt(1)
        assertTrue(background.performClick())
        assertTrue(panelLabels().single { it.text == "龙娘插画" }.isSelected)
        assertTrue(panelLabels().single { it.text == "纯净阅读" }.performClick())
        assertSame(page, value("overlay"))
        assertEquals("聊天背景，纯净阅读", background.contentDescription)
        val font = list.getChildAt(0)
        assertTrue(font.performClick())
        assertTrue(panelLabels().single { it.text == "标准" }.isSelected)
        assertTrue(panelLabels().single { it.text == "较大" }.performClick())
        assertSame(page, value("overlay"))
        assertEquals("聊天字号，较大", font.contentDescription)
    }

    @Test fun switchingHistoryTabsAndModelOptionsKeepsEachViewport() {
        call("openDrawer")
        val drawer=value("overlay")
        val drawerViewport=value("activeScroll")
        val pinned=panelLabels().first { it.contentDescription=="会话分类：置顶" }
        assertTrue(pinned.performClick())
        assertTrue(pinned.isSelected)
        assertSame(drawer,value("overlay"))
        assertSame(drawerViewport,value("activeScroll"))
        call("closeOverlay")
        val available=JSONArray().put(JSONObject().put("id","a").put("name","模型 A")
            .put("efforts",JSONArray().put("medium")))
        set("models",available)
        call("drawModels")
        val modelsPanel=value("overlay")
        val modelsViewport=value("activeScroll")
        val save=panelLabels().first { it.text=="保存" }
        assertTrue(panelLabels().first { it.text=="模型 A" }.performClick())
        assertTrue(panelLabels().first { it.text=="均衡" }.performClick())
        assertTrue(panelLabels().first { it.text=="✓ 模型 A" }.performClick())
        assertEquals("medium",value("selectedEffort"))
        assertSame(modelsPanel,value("overlay"))
        assertSame(modelsViewport,value("activeScroll"))
        assertSame(save,panelLabels().first { it.text=="保存" })
    }

    @Test fun horizontalReturnsFollowTheFingerAndKeepTheRevealedPageAttached() {
        call("settingsPage")
        val settings = value("overlay") as View
        call("inputHelp")
        val tip = value("overlay") as View
        layout()
        android.provider.Settings.Global.putFloat(activity.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val start = SystemClock.uptimeMillis()
        fun touch(action: Int, x: Float) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, 210f, 0)
            activity.dispatchTouchEvent(event)
            event.recycle()
        }

        touch(MotionEvent.ACTION_DOWN, 375f)
        touch(MotionEvent.ACTION_MOVE, 330f)
        assertEquals(0f, tip.translationX, .1f)
        assertNotNull(settings.parent)
        var detached = false
        settings.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) { detached = true }
        })
        touch(MotionEvent.ACTION_MOVE, 250f)
        assertEquals(-80f, tip.translationX, .1f)
        touch(MotionEvent.ACTION_UP, 175f)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        assertSame(settings, value("overlay"))
        assertFalse(detached)
    }

    @Test fun companionFollowsBothVerticalGesturesAndReversingCancelsTheEntry() {
        android.provider.Settings.Global.putFloat(activity.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val main = shadowOf(Looper.getMainLooper())
        val start = SystemClock.uptimeMillis()
        fun touch(action: Int, y: Float) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 250f, y, 0)
            activity.dispatchTouchEvent(event)
            event.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 25f)
        touch(MotionEvent.ACTION_MOVE, 65f)
        val page = value("overlay") as View
        layout()
        val initial = page.translationY
        assertTrue(initial < -300f)
        touch(MotionEvent.ACTION_MOVE, 120f)
        assertEquals(initial + 55f, page.translationY, .1f)
        touch(MotionEvent.ACTION_MOVE, 30f)
        assertEquals(initial, page.translationY, .1f)
        touch(MotionEvent.ACTION_UP, 30f)
        main.idleFor(java.time.Duration.ofMillis(400))
        assertEquals("chat", value("mode"))

        touch(MotionEvent.ACTION_DOWN, 25f)
        touch(MotionEvent.ACTION_MOVE, 82f)
        layout()
        touch(MotionEvent.ACTION_UP, 180f)
        main.idleFor(java.time.Duration.ofMillis(500))
        val open = value("overlay") as View
        assertEquals("companion", value("mode"))
        assertEquals(0f, open.translationY, .1f)

        touch(MotionEvent.ACTION_DOWN, 250f)
        touch(MotionEvent.ACTION_MOVE, 215f)
        assertEquals(0f, open.translationY, .1f)
        touch(MotionEvent.ACTION_MOVE, 140f)
        assertEquals(-75f, open.translationY, .1f)
        touch(MotionEvent.ACTION_CANCEL, 140f)
        main.idleFor(java.time.Duration.ofMillis(500))
        assertSame(open, value("overlay"))
        assertEquals(0f, open.translationY, .1f)

        touch(MotionEvent.ACTION_DOWN, 250f)
        touch(MotionEvent.ACTION_MOVE, 184f)
        touch(MotionEvent.ACTION_UP, 114f)
        main.idleFor(java.time.Duration.ofMillis(500))
        assertEquals("chat", value("mode"))
    }

    @Test fun headerPullOpensCompanionAndUsageLivesInSettings() {
        fun pull(distance: Float, end: Int = MotionEvent.ACTION_UP) {
            val start = SystemClock.uptimeMillis()
            val y = 25f
            for ((index, action) in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, end).withIndex()) {
                val event = MotionEvent.obtain(start, start+index*40L, action, 250f, y+index*distance/2, 0)
                activity.dispatchTouchEvent(event)
                event.recycle()
            }
        }

        pull(45f)
        assertEquals("chat", value("mode"))
        pull(190f, MotionEvent.ACTION_CANCEL)
        assertEquals("chat", value("mode"))
        pull(190f)
        assertEquals("companion", value("mode"))
        val panel = value("overlay") as ViewGroup
        assertTrue(panel.findViewWithTag<View>("companion-avatar").performClick())
        assertEquals("好舒服呀。", panel.findViewWithTag<TextView>("companion-caption").text.toString())
        swipe(left = true)
        assertEquals("chat", value("mode"))
        call("settingsPage")
        val settings = value("overlay") as ViewGroup
        assertTrue(settings.findViewWithTag<View>("settings-usage").performClick())
        assertEquals("usage", value("mode"))
        swipe(left = true)
        assertEquals("settings", value("mode"))
        assertSame(settings, value("overlay"))
    }

    @Test fun refreshingUsageAndProjectsKeepsTheirExistingPanels() {
        for(name in listOf("usagePage","projectPicker")) {
            val open=MainActivity::class.java.getDeclaredMethod(name,Boolean::class.javaPrimitiveType)
                .apply { isAccessible=true }
            open.invoke(activity,false)
            val page=value("overlay")
            val viewport=value("activeScroll")
            open.invoke(activity,true)
            assertSame(page,value("overlay"))
            assertSame(viewport,value("activeScroll"))
            call("closeOverlay")
        }
    }

}
