package dev.smartwheel

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class WheelModelTest {
    private fun gate() = GestureObserver(96,40,26)

    @Test fun rejectsTapsLongPressAxisAndWrongStart() {
        val g = gate()
        for ((x,y) in listOf(12f to 12f,13f to 85f,80f to 15f,45f to 5f)) {
            assertTrue(g.begin(10f,10f,100))
            assertFalse(g.finish(x,y,200))
        }
        assertFalse(g.begin(100f,10f,0))
        assertFalse(g.finish(165f,65f,200))
        g.begin(10f,10f,0)
        assertFalse(g.finish(100f,100f,800))
        g.begin(10f,10f,0)
        g.move(60f,12f,50)
        assertFalse(g.finish(70f,70f,90))
    }

    @Test fun toleratesInitialWobbleAndShortHold() {
        val g = gate()
        g.begin(20f,20f,10)
        g.move(44f,23f,64)
        g.move(72f,65f,200)
        assertTrue(g.finish(70f,67f,840))
        assertFalse(g.finish(70f,67f,850))
    }

    @Test fun cancelsReversalOrPointerInterruption() {
        val g = gate()
        g.begin(40f,40f,0)
        g.move(100f,100f,100)
        assertFalse(g.finish(43f,42f,150))
        g.begin(40f,40f,0)
        g.move(100f,100f,100)
        g.cancel()
        assertFalse(g.finish(110f,110f,200))
    }

    @Test fun honorWinCornerTracesBothRotations() {
        val g = gate()
        for ((w,h) in listOf(1272 to 2800,2800 to 1272)) {
            for (px in listOf(1,40,112,194,320)) for (py in listOf(2,52,140,190,260,325)) {
                val x = w-px
                val y = h-py
                assertTrue(g.begin((w-x)/3.5f,(h-y)/3.5f,0))
                assertTrue(g.finish((w-x+350)/3.5f,(h-y+340)/3.5f,260))
            }
        }
    }

    @Test fun ordinarySwipesFromCornerDoNotMatch() {
        val g = gate()
        for (i in 0..96) for (length in 0..222 step 3) {
            val p = i.toFloat()
            g.begin(p,p,10)
            assertFalse(g.finish(p+length,p+4f,150))
            g.begin(p,p,10)
            assertFalse(g.finish(p+3f,p+length,150))
        }
    }

    @Test fun offsetMovesOnlyTheChosenZone() {
        val g = GestureObserver(64,44,22,16,tipEnabled = false)
        assertFalse(g.begin(0f,0f,0))
        assertTrue(g.begin(0f,16f,0))
        assertTrue(g.finish(50f,65f,140))
    }

    @Test fun arcIsAlwaysCircularAndTouchTargetsStayClear() {
        for (w in listOf(140f,280f,320f,363f,412f,600f,840f))
            for (h in listOf(140f,240f,360f,720f,880f))
                for (n in 1..5) for (size in listOf(146,172,181,202,214,232)) for (scale in 0..8) {
                    val a = ArcLayout.forScreen(w,h,n,size,scale,0)
                    assertTrue(a.slots in 1..n)
                    assertTrue(a.side <= min(w,h))
                    assertTrue(a.outer*(1f+scale/100f) + 4f <= a.side)
                    for (i in 0 until a.slots) {
                        val x = a.x(i.toFloat())
                        val y = a.y(i.toFloat())
                        assertEquals(a.radius,hypot(x,y),.001f)
                        assertTrue(x in 24f..a.side-24f && y in 24f..a.side-24f)
                        if (i > 0) assertTrue(hypot(x-a.x(i-1f),y-a.y(i-1f)) >= 51.99f)
                    }
                }
        assertEquals(0,ArcLayout(100f,180,4,4).slots)
        assertEquals(0,ArcLayout(360f,180,0,4).slots)
    }

    @Test fun navigationHandleClearsDefaultIconTrack() {
        for ((radius,count) in listOf(Option.PORTRAIT_RADIUS.default to 5,Option.LANDSCAPE_RADIUS.default to 4)) {
            val a = ArcLayout.forScreen(363f,800f,5,radius,4,0)
            assertEquals(count,a.slots)
            assertTrue(a.y(0f) >= 36.5f)
            assertTrue(a.x(count-1f) >= 36.5f)
        }
    }

    @Test fun orientationDoesNotStretchSector() {
        val p = ArcLayout.forScreen(363f,740f,5,202,4,0)
        val l = ArcLayout.forScreen(740f,302f,5,202,4,0)
        assertEquals(5,l.slots)
        assertEquals(5,p.slots)
        assertEquals(p.side,l.side,0f)
        for (i in 0..40) {
            val slot = i/10f
            assertEquals(p.x(slot),l.x(slot),.001f)
            assertEquals(p.y(slot),l.y(slot),.001f)
            assertEquals(p.x(slot),p.y(4f-slot),.001f)
            assertEquals(slot,l.along(l.x(slot),l.y(slot))/l.step,.001f)
        }
    }

    @Test fun carouselClampsAndSnaps() {
        val c = ArcCarouselController(12,5)
        c.move(-100f)
        assertEquals(0,c.stop)
        c.move(2.6f)
        assertEquals(3f,c.target(0f),0f)
        assertEquals(6f,c.target(800f),0f)
        assertEquals(0f,c.target(-800f),0f)
        c.move(99f)
        assertEquals(7,c.stop)
        assertEquals(0f,ArcCarouselController(1,1).target(500f),0f)
    }

    @Test fun vibrationIsThrottled() {
        val h = HapticThrottle()
        assertTrue(h.allow(0))
        assertFalse(h.allow(64))
        assertTrue(h.allow(65))
        assertFalse(h.allow(66))
    }

    @Test fun continuousGestureTakesOnlyOneQualifiedMove() {
        val g = GestureObserver(96,32,26)
        assertTrue(g.begin(11f,10f,100))
        g.move(18f,12f,120)
        assertFalse(g.takeDrag())
        g.move(34f,34f,180)
        assertTrue(g.takeDrag())
        assertFalse(g.takeDrag())
        assertFalse(g.finish(72f,72f,260))
        for (i in 0..110) {
            g.begin(0f,0f,100)
            g.move(i.toFloat(),3f,140)
            assertFalse(g.takeDrag())
            g.begin(0f,0f,100)
            g.move(4f,i.toFloat(),140)
            assertFalse(g.takeDrag())
        }
        g.begin(20f,30f,400)
        g.move(90f,90f,500)
        g.cancel()
        assertFalse(g.takeDrag())
    }

    @Test fun releaseHitBlankAndOutsideAreDistinct() {
        for (count in 0..12) for (land in listOf(false,true)) {
            val a = ArcLayout.forScreen(if (land) 800f else 363f, if (land) 363f else 800f,
                count.coerceAtMost(5), if (land) 172 else 202,4,0)
            assertTrue(a.inside(20f,20f))
            assertEquals(-1,a.hit(20f,20f,0f,count))
            assertFalse(a.inside(a.outer*.8f,a.outer*.8f))
            assertFalse(a.inside(-1f,10f))
            assertTrue(a.inside(0f,a.outer))
            for (offset in 0..count-a.slots) for (i in 0 until a.slots) {
                val x = a.x(i.toFloat())
                val y = a.y(i.toFloat())
                assertEquals(offset+i,a.hit(x,y,offset.toFloat(),count))
                assertEquals(-1,a.hit(a.outer+2f,y,offset.toFloat(),count))
            }
        }
    }

    @Test fun appOrGameNeverFallsBackToFullScreen() {
        assertEquals(OpenMode.UNSUPPORTED,launchMode(false,false,false))
        assertEquals(OpenMode.FREEFORM,launchMode(false,false,true))
        assertEquals(OpenMode.FULLSCREEN,launchMode(false,true,false))
        for (home in listOf(true,false)) for (support in listOf(true,false)) {
            assertEquals(OpenMode.CLOSE,launchMode(true,home,support))
        }
    }

    @Test fun honorModeNormalizationMustNotAbortFreeform() {
        // This firmware maps legacy notification mode 102 to its native mode 5.
        fun honorSetter(input: Int) = if (input == 102) 5 else input
        var stored = -1
        var requested = -1
        var sends = 0
        FreeformLaunch.submit({ requested=it; stored=honorSetter(it) },{stored}) { sends++ }
        assertEquals(5,requested)
        assertEquals(5,stored)
        assertEquals(1,sends)
        for (value in listOf(0,1,2,6)) {
            assertThrows(FreeformLaunch.ModeMismatch::class.java) {
                FreeformLaunch.submit({}, {value}) { sends++ }
            }
        }
        assertEquals(1,sends)
    }

    @Test fun noSecondDispatchOnRejectedSmallWindow() {
        var calls = 0
        assertThrows(SecurityException::class.java) {
            FreeformLaunch.submit({}, {5}) { calls++; throw SecurityException() }
        }
        assertEquals(1,calls)
    }

    @Test fun sharpCornerCanTriggerBeforeSystemNavigation() {
        for (offset in listOf(0,16,36)) for (pixel in listOf(-1,0,1,4,15,52,95,110)) {
            val p = pixel/3.5f
            val g = GestureObserver(96,40,26,offset)
            assertTrue(g.begin(p,p,100))
            g.move(p+4f,p+4f,112)
            assertFalse(g.takeDrag())
            g.move(p+7f,p+7f,132)
            assertTrue(g.takeDrag())
            assertFalse(g.takeDrag())
        }
    }

    @Test fun tipDoesNotClaimAxisSwipesTapsOrOrdinaryInteriorStarts() {
        for ((x,y) in listOf(0f to 0f,1f to 28f,28f to 1f,32f to 32f)) {
            for (d in 0..100) for ((dx,dy) in listOf(d.toFloat() to 4f,3f to d.toFloat())) {
                val g = GestureObserver(96,32,26)
                g.begin(x,y,0)
                g.move(x+dx,y+dy,60)
                assertFalse(g.takeDrag())
            }
        }
        val g = GestureObserver(96,32,26)
        for ((x,y) in listOf(4f to 55f,55f to 4f,44f to 44f)) {
            assertTrue(g.begin(x,y,0))
            g.move(x+9,y+9,60)
            assertFalse(g.takeDrag())
            g.move(x+25,y+25,160)
            assertTrue(g.takeDrag())
        }
        g.begin(0f,0f,60)
        g.move(8f,8f,430)
        assertFalse(g.takeDrag())
        assertFalse(g.begin(-5f,1f,0))
        assertFalse(g.begin(1f,Float.NaN,0))
    }

    @Test fun retainedTapIsSingleAndBoundToTheSameIconAndStroke() {
        val t = IconTap()
        t.begin(2,44f,48f,50)
        assertEquals(2,t.release(2,51f,45f,50))
        assertEquals(-1,t.release(2,51f,45f,50))
        t.begin(1,44f,48f,51)
        assertEquals(-1,t.release(2,46f,45f,51))
        t.begin(1,44f,48f,52)
        t.move(44f,81f)
        assertEquals(-1,t.release(1,44f,48f,52))
        t.begin(2,44f,48f,53)
        assertEquals(-1,t.release(2,44f,48f,54))
        t.begin(1,44f,48f,55)
        t.cancel()
        assertEquals(-1,t.release(1,44f,48f,55))
    }

    @Test fun confirmationRequiresVisibleFreeformTask() {
        assertEquals(WindowState.WAITING,windowState(emptyList(),false))
        assertEquals(WindowState.MISSING,windowState(emptyList(),true))
        assertEquals(WindowState.HIDDEN,windowState(listOf(TargetTask(1,5,false)),true))
        assertEquals(WindowState.OTHER,windowState(listOf(TargetTask(3,6,true)),true))
        assertEquals(WindowState.FULLSCREEN,windowState(listOf(TargetTask(1,1,true)),true))
        assertEquals(WindowState.VISIBLE,windowState(listOf(TargetTask(1,1,false),TargetTask(5,5,true)),false))
    }

    @Test fun launcherAliasChangesStayWithinAvailableEntries() {
        assertEquals("alias",preferredEntry("alias",listOf("main","alias"),"main"))
        assertEquals("main",preferredEntry("old",listOf("main"),null))
        assertEquals("new",preferredEntry("old",listOf("main","new"),"new"))
        assertNull(preferredEntry("old",listOf("main","other"),"unknown"))
        assertNull(preferredEntry("old",emptyList(),"old"))
    }

    @Test fun mirrorCornerStrokeAndRejectAxisInBothOrientations() {
        for (width in listOf(1272,2800)) for (side in WheelCorner.entries) {
            val left = side == WheelCorner.LEFT
            val edge = if (left) 0f else width.toFloat()
            assertEquals(side,WheelCorner.nearest(width,edge))
            for (dp in listOf(0f,1f,23f,64f,95f)) {
                val raw = if (left) dp*3.5f else width-dp*3.5f
                val chosen = WheelCorner.nearest(width,raw)
                assertEquals(side,chosen)
                val start = chosen.inward(width,raw)/3.5f
                val next = chosen.inward(width,raw + if (left) 140f else -140f)/3.5f
                val g = gate()
                assertTrue(g.begin(start,dp,0))
                g.move(next,dp+40f,90)
                assertTrue(g.takeDrag())
                assertTrue(g.begin(start,dp,0))
                g.move(next,dp,90)
                assertFalse(g.takeDrag())
            }
        }
    }

    @Test fun mirroredSlotsKeepOrderAndStayBoundAcrossTheMidpoint() {
        for ((w,h) in listOf(1272 to 2800,2800 to 1272)) {
            val arc = ArcLayout.forScreen(w/3.5f,h/3.5f,5,if (w<h) 214 else 181,4,0)
            for (corner in WheelCorner.entries) {
                val base = corner.origin(w)
                for (slot in 0 until arc.slots) {
                    val x = arc.x(slot.toFloat())
                    val y = arc.y(slot.toFloat())
                    val screenX = base + corner.direction*x*3.5f
                    val relative = corner.inward(w,screenX)/3.5f
                    assertEquals(slot+2,arc.hit(relative,y,2f,9))
                }
                val far = if (corner == WheelCorner.LEFT) w-1f else 1f
                assertFalse(arc.inside(corner.inward(w,far)/3.5f,1f))
            }
        }
    }

    @Test fun restartTargetsOnlyExactSystemUiMainProcess() {
        val pkg = "com.android.systemui"
        assertTrue(RestartGate.hostMatches(pkg,pkg,10123,10123))
        for (other in listOf("system_server","android","com.android.systemui:screenshot",
            "com.android.launcher","dev.smartwheel.xp","com.android.systemui.fake","")) {
            assertFalse(RestartGate.hostMatches(pkg,other,10123,10123))
            assertFalse(RestartGate.hostMatches(other,pkg,10123,10123))
        }
        assertFalse(RestartGate.hostMatches(pkg,pkg,10124,10123))
        assertFalse(RestartGate.hostMatches(pkg,pkg,0,0))
    }

    @Test fun restartRequiresMatchingSenderAndUid() {
        assertTrue(RestartGate.senderMatches(ModuleLink.PACKAGE,12450,12450))
        assertFalse(RestartGate.senderMatches(null,12450,12450))
        assertFalse(RestartGate.senderMatches(ModuleLink.PACKAGE,-1,12450))
        assertFalse(RestartGate.senderMatches("another.app",12450,12450))
    }

    @Test fun restartRejectsDuplicatesStaleRequestsAndEarlyRepeats() {
        val gate = RestartGate("current")
        for (session in listOf(null,"","old")) {
            assertEquals(SystemUiRestart.DENIED,gate.authorize(session,20,60000))
        }
        for (age in listOf(-1L,3001L)) {
            assertEquals(SystemUiRestart.DENIED,gate.authorize("current",age,60000))
        }
        assertEquals(SystemUiRestart.TOO_SOON,gate.authorize("current",20,29999))
        assertEquals(SystemUiRestart.REQUEST,gate.authorize("current",20,30000))
        assertEquals(SystemUiRestart.DENIED,gate.authorize("current",21,30001))
    }

    @Test fun restartConfirmationNeedsNewInstance() {
        for (after in listOf(null,"","old")) assertFalse(SystemUiRestart.reconnected("old",after))
        assertTrue(SystemUiRestart.reconnected("old","new"))
    }

    @Test fun invalidPreferencesFallBackSafely() {
        for (k in Option.entries) {
            assertEquals(k.default,k.checked(null))
            assertEquals(k.default,k.checked(Int.MAX_VALUE))
            assertEquals(k.default,k.checked(-1))
        }
        assertEquals(12,Option.LIMIT.checked(13))
        assertEquals(20,Option.LIMIT.checked(20))
    }
}