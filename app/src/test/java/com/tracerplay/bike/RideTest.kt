package com.tracerplay.bike

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every scenario the old bike code and the project notes describe, on the pure machine: no clocks, no Android. */
class RideTest {

    private val net = NetRef("bike-wifi")
    private val other = NetRef("home-wifi")

    /** Drives the machine and records every effect, so a test reads as the story of a ride. */
    private class Drive(start: RideState = Ride.initial(autoStart = true, riderStopped = false)) {
        var s = start
        val fx = mutableListOf<RideEffect>()
        fun send(vararg events: RideEvent): Drive {
            for (e in events) { val t = Ride.reduce(s, e); s = t.state; fx += t.effects }
            return this
        }
        fun clear() = fx.clear()
        val phase get() = s.phase
        fun did(effect: RideEffect) = effect in fx
        fun count(effect: RideEffect) = fx.count { it == effect }
    }

    private fun Drive.rideUp(): Drive = send(
        RideEvent.Boot, RideEvent.WifiFound(net), RideEvent.DashReachable(net, "192.168.0.1", 12345),
        RideEvent.DashRegistered(), RideEvent.DashStreaming,
    )

    // ---- bike on, cold ----

    @Test fun bikeOnCold_joinsDialsRegistersAndStartsCarPlay() {
        val d = Drive()
        d.send(RideEvent.Boot)
        assertEquals(Phase.Joining, d.phase); assertTrue(d.did(RideEffect.StartWifi))

        d.send(RideEvent.WifiFound(net))
        assertEquals(Phase.Dialling, d.phase); assertTrue(d.did(RideEffect.Dial(net)))

        d.send(RideEvent.DashReachable(net, "192.168.0.1", 12345))
        assertTrue(d.did(RideEffect.DashStart(net, "192.168.0.1", 12345)))
        assertFalse("CarPlay waits for the dash to register", d.did(RideEffect.StartCarPlay))

        d.send(RideEvent.DashRegistered())
        assertEquals(Phase.Registered, d.phase)
        assertTrue(d.did(RideEffect.StartCarPlay)); assertTrue(d.did(RideEffect.AcquireWake))
        assertTrue(d.did(RideEffect.NoteWorked("192.168.0.1")))
        assertTrue(d.did(RideEffect.SetTimer(TimerId.CarPlayRetry, Ride.CARPLAY_RETRY_MILLIS)))

        d.send(RideEvent.DashStreaming)
        assertEquals(Phase.Streaming, d.phase)
    }

    @Test fun theDashLeavingTheAppAndComingBackKeepsTheSession() {
        val d = Drive().rideUp()
        d.send(RideEvent.DashVideoStopped); assertEquals(Phase.Registered, d.phase)
        d.send(RideEvent.DashStreaming); assertEquals(Phase.Streaming, d.phase)
    }

    @Test fun powerComingOnWhileLookingForTheWifiRetriesNow() {
        val d = Drive().send(RideEvent.Boot)
        d.send(RideEvent.PowerIn)
        assertTrue(d.did(RideEffect.RetryWifiNow(hurry = true)))
        d.clear(); d.send(RideEvent.WifiFound(net), RideEvent.PowerIn)
        assertFalse("already joined: no retry", d.did(RideEffect.RetryWifiNow(hurry = true)))
    }

    @Test fun carPlayIsRetriedWhileTheBikeIsOnAndStopsRetryingWhenItIsOff() {
        val d = Drive().rideUp(); d.clear()
        d.send(RideEvent.Timer(TimerId.CarPlayRetry))
        assertTrue(d.did(RideEffect.StartCarPlay))
        assertTrue(d.did(RideEffect.SetTimer(TimerId.CarPlayRetry, Ride.CARPLAY_RETRY_MILLIS)))
        d.clear(); d.send(RideEvent.WifiLost(net), RideEvent.Timer(TimerId.CarPlayRetry))
        assertFalse(d.did(RideEffect.StartCarPlay))
    }

    // ---- bike off, Wi-Fi lost first ----

    @Test fun theBikeWifiGoneStopsCarPlayAtOnceWithNoGrace() {
        val d = Drive().rideUp(); d.clear()
        d.send(RideEvent.WifiLost(net))
        assertEquals(Phase.Stopping, d.phase)
        assertTrue(d.did(RideEffect.StopCarPlay)); assertTrue(d.did(RideEffect.DashStop)); assertTrue(d.did(RideEffect.ReleaseWake))
        assertFalse(d.fx.any { it is RideEffect.SetTimer && it.id == TimerId.Grace })
    }

    @Test fun theSdlSocketClosingBeforeAndroidReportsTheLossStillStopsAtOnce() {
        val d = Drive().rideUp(); d.clear()
        d.send(RideEvent.DashEnded("socket closed", networkGone = true))
        assertTrue(d.did(RideEffect.StopCarPlay))
        assertFalse(d.fx.any { it is RideEffect.SetTimer && it.id == TimerId.Grace })
    }

    @Test fun aLateWifiLossAfterTheGraceStartedStopsAtOnce() {
        val d = Drive().rideUp()
        d.send(RideEvent.DashEnded("socket closed", networkGone = false))
        assertTrue(d.s.graceRunning); d.clear()
        d.send(RideEvent.WifiLost(net))
        assertTrue(d.did(RideEffect.StopCarPlay))
        assertTrue(d.did(RideEffect.CancelTimer(TimerId.Grace)))
        assertFalse(d.s.graceRunning)
    }

    @Test fun aWifiLossForAnotherNetworkIsIgnored() {
        val d = Drive().rideUp(); d.clear()
        d.send(RideEvent.WifiLost(other))
        assertEquals(Phase.Streaming, d.phase); assertTrue(d.fx.isEmpty())
    }

    @Test fun afterTheStopTheRideLooksForTheWifiAgainAndBikeOnRestartsCarPlay() {
        val d = Drive().rideUp()
        d.send(RideEvent.WifiLost(net), RideEvent.CarPlayStopped)
        assertEquals(Phase.Joining, d.phase); assertFalse(d.s.armed); d.clear()
        d.send(
            RideEvent.WifiFound(net), RideEvent.DashReachable(net, "192.168.0.1", 12345), RideEvent.DashRegistered(),
        )
        assertTrue("CarPlay starts again with the bike", d.did(RideEffect.StartCarPlay))
    }

    @Test fun theWifiReturningWhileCarPlayIsStillStoppingDialsOnlyAfterTheStop() {
        val d = Drive().rideUp()
        d.send(RideEvent.WifiLost(net)); d.clear()
        d.send(RideEvent.WifiFound(net))
        assertEquals(Phase.Stopping, d.phase); assertFalse(d.did(RideEffect.Dial(net)))
        d.send(RideEvent.CarPlayStopped)
        assertEquals(Phase.Dialling, d.phase); assertTrue(d.did(RideEffect.Dial(net)))
    }

    @Test fun aStopThatNeverReportsDoesNotWedgeTheRide() {
        val d = Drive().rideUp()
        d.send(RideEvent.WifiLost(net)); assertTrue(d.did(RideEffect.SetTimer(TimerId.StopTimeout, Ride.STOP_TIMEOUT_MILLIS)))
        d.send(RideEvent.Timer(TimerId.StopTimeout))
        assertEquals(Phase.Joining, d.phase)
    }

    @Test fun theWifiGoneBeforeTheDashEverRegisteredDoesNotTouchCarPlay() {
        val d = Drive().send(RideEvent.Boot, RideEvent.WifiFound(net), RideEvent.DashReachable(net, "h", 1))
        d.clear(); d.send(RideEvent.WifiLost(net))
        assertEquals(Phase.Joining, d.phase); assertFalse(d.did(RideEffect.StopCarPlay)); assertTrue(d.did(RideEffect.DashStop))
    }

    // ---- power lost: 20 s grace ----

    @Test fun powerLostForTheGraceStopsCarPlayButKeepsTheDash() {
        val d = Drive().rideUp(); d.clear()
        d.send(RideEvent.PowerOut)
        assertTrue(d.did(RideEffect.SetTimer(TimerId.Grace, 20_000L))); assertFalse(d.did(RideEffect.StopCarPlay))
        d.send(RideEvent.Timer(TimerId.Grace))
        assertTrue(d.did(RideEffect.StopCarPlay)); assertEquals(Phase.Stopping, d.phase)
        d.send(RideEvent.CarPlayStopped)
        assertEquals("the dash is still there", Phase.Registered, d.phase); assertTrue(d.s.dashUp)
    }

    @Test fun powerBackInsideTheGraceKeepsCarPlay() {
        val d = Drive().rideUp()
        d.send(RideEvent.PowerOut); d.clear()
        d.send(RideEvent.PowerIn)
        assertTrue(d.did(RideEffect.CancelTimer(TimerId.Grace)))
        d.send(RideEvent.Timer(TimerId.Grace)) // a stale fire does nothing
        assertFalse(d.did(RideEffect.StopCarPlay)); assertEquals(Phase.Streaming, d.phase)
    }

    @Test fun powerBackAfterAPowerStopStartsCarPlayAgainAndItCanStopAgain() {
        val d = Drive().rideUp()
        d.send(RideEvent.PowerOut, RideEvent.Timer(TimerId.Grace), RideEvent.CarPlayStopped); d.clear()
        d.send(RideEvent.PowerIn)
        assertTrue(d.did(RideEffect.StartCarPlay)); assertTrue(d.s.armed)
        d.clear(); d.send(RideEvent.PowerOut, RideEvent.Timer(TimerId.Grace))
        assertTrue("it can stop again", d.did(RideEffect.StopCarPlay))
    }

    @Test fun powerBackWhileCarPlayIsStillStoppingStartsItAfterTheStop() {
        val d = Drive().rideUp()
        d.send(RideEvent.PowerOut, RideEvent.Timer(TimerId.Grace), RideEvent.PowerIn)
        assertFalse(d.count(RideEffect.StartCarPlay) > 1)
        d.clear(); d.send(RideEvent.CarPlayStopped)
        assertTrue(d.did(RideEffect.StartCarPlay)); assertEquals(Phase.Registered, d.phase)
    }

    @Test fun powerLostBeforeTheDashEverRegisteredIsIgnored() {
        val d = Drive().send(RideEvent.Boot, RideEvent.WifiFound(net)); d.clear()
        d.send(RideEvent.PowerOut)
        assertTrue(d.fx.isEmpty())
    }

    @Test fun aSecondPowerLossDuringTheGraceDoesNotRestartIt() {
        val d = Drive().rideUp(); d.send(RideEvent.PowerOut); d.clear()
        d.send(RideEvent.PowerOut)
        assertTrue(d.fx.isEmpty())
    }

    // ---- the dash session ends: redial on the same network ----

    @Test fun theDashSessionEndingRedialsOnTheSameNetworkAndKeepsCarPlayWhenItIsBack() {
        val d = Drive().rideUp(); d.clear()
        d.send(RideEvent.DashEnded("closed", networkGone = false))
        assertEquals(Phase.Dialling, d.phase)
        assertTrue(d.did(RideEffect.DashStop)); assertTrue(d.did(RideEffect.ReleaseWake))
        assertTrue(d.did(RideEffect.SetTimer(TimerId.Redial, Ride.REDIAL_MILLIS)))
        assertTrue(d.did(RideEffect.SetTimer(TimerId.Grace, Ride.GRACE_MILLIS)))
        assertFalse(d.did(RideEffect.StopCarPlay))

        d.clear(); d.send(RideEvent.Timer(TimerId.Redial))
        assertTrue("same network, no new join", d.did(RideEffect.Dial(net)))
        d.send(RideEvent.DashReachable(net, "192.168.0.1", 12345), RideEvent.DashRegistered())
        assertTrue(d.did(RideEffect.CancelTimer(TimerId.Grace)))
        assertFalse("CarPlay was never stopped, so it is not restarted", d.did(RideEffect.StartCarPlay))
        assertTrue(d.did(RideEffect.AcquireWake))
    }

    @Test fun aDashThatStaysGonePastTheGraceStopsCarPlayThenRedialsAfterTheStop() {
        val d = Drive().rideUp()
        d.send(RideEvent.DashEnded("closed", false), RideEvent.Timer(TimerId.Grace))
        assertEquals(Phase.Stopping, d.phase); d.clear()
        d.send(RideEvent.CarPlayStopped)
        assertEquals(Phase.Dialling, d.phase); assertTrue(d.did(RideEffect.Dial(net)))
    }

    @Test fun theDashRegisteringWhileCarPlayStopsStartsCarPlayAfterTheStop() {
        val d = Drive().rideUp()
        d.send(RideEvent.DashEnded("closed", false), RideEvent.Timer(TimerId.Redial),
            RideEvent.DashReachable(net, "192.168.0.1", 12345), RideEvent.Timer(TimerId.Grace))
        assertEquals(Phase.Stopping, d.phase); d.clear()
        d.send(RideEvent.DashRegistered())
        assertFalse("not while CarPlay is still stopping", d.did(RideEffect.StartCarPlay))
        d.send(RideEvent.CarPlayStopped)
        assertTrue(d.did(RideEffect.StartCarPlay)); assertEquals(Phase.Registered, d.phase)
    }

    @Test fun aSessionThatFailsBeforeRegisteringJustRedials() {
        val d = Drive().send(RideEvent.Boot, RideEvent.WifiFound(net), RideEvent.DashReachable(net, "h", 1)); d.clear()
        d.send(RideEvent.DashEnded("refused", false))
        assertEquals(Phase.Dialling, d.phase)
        assertTrue(d.did(RideEffect.SetTimer(TimerId.Redial, Ride.REDIAL_MILLIS)))
        assertFalse(d.did(RideEffect.StopCarPlay)); assertFalse(d.fx.any { it is RideEffect.SetTimer && it.id == TimerId.Grace })
    }

    // ---- rider Stop is a deliberate opt-out ----

    @Test fun riderStopThenAPowerCycleStaysStopped() {
        val d = Drive().rideUp()
        d.send(RideEvent.RiderStop)
        assertEquals(Phase.Off, d.phase); assertTrue(d.s.riderStopped)
        assertTrue(d.did(RideEffect.Persist(riderStopped = true, autoStart = false)))
        assertTrue(d.did(RideEffect.StopWifi)); assertTrue(d.did(RideEffect.DashStop))
        d.clear()
        d.send(RideEvent.PowerOut, RideEvent.PowerIn, RideEvent.Boot, RideEvent.WifiFound(net), RideEvent.PowerIn)
        assertEquals(Phase.Off, d.phase); assertTrue(d.fx.none { it === RideEffect.StartWifi || it === RideEffect.StartCarPlay })
    }

    @Test fun riderStopIgnoresATimerAlreadyInFlight() {
        val d = Drive().rideUp(); d.send(RideEvent.PowerOut, RideEvent.RiderStop); d.clear()
        d.send(RideEvent.Timer(TimerId.Grace), RideEvent.Timer(TimerId.CarPlayRetry), RideEvent.Timer(TimerId.Redial))
        assertTrue(d.fx.isEmpty())
    }

    @Test fun bootAfterRiderStopDoesNotStartEvenIfItWasStartedBefore() {
        val d = Drive(Ride.initial(autoStart = false, riderStopped = true))
        d.send(RideEvent.Boot)
        assertEquals(Phase.Off, d.phase); assertFalse(d.did(RideEffect.StartWifi))
    }

    @Test fun bootNeverStartedDoesNotStart() {
        val d = Drive(Ride.initial(autoStart = false, riderStopped = false)).send(RideEvent.Boot)
        assertEquals(Phase.Off, d.phase)
    }

    @Test fun onlyAnExplicitRiderStartBringsItBack() {
        val d = Drive().rideUp(); d.send(RideEvent.RiderStop); d.clear()
        d.send(RideEvent.RiderStart)
        assertEquals(Phase.Joining, d.phase); assertFalse(d.s.riderStopped)
        assertTrue(d.did(RideEffect.Persist(riderStopped = false, autoStart = true))); assertTrue(d.did(RideEffect.StartWifi))
    }

    @Test fun riderStartOnARunningRideChangesNothing() {
        val d = Drive().rideUp(); d.clear()
        d.send(RideEvent.RiderStart)
        assertEquals(Phase.Streaming, d.phase); assertFalse(d.did(RideEffect.StartWifi))
    }

    @Test fun aReinstalledAppRestartsAfterBootOnlyIfItWasStartedOnce() {
        val d = Drive(Ride.initial(autoStart = true, riderStopped = false)).send(RideEvent.Boot)
        assertEquals(Phase.Joining, d.phase)
    }

    @Test fun powerComingOnWakesAnIdleServiceThatWasStartedOnce() {
        val d = Drive(Ride.initial(autoStart = true, riderStopped = false)).send(RideEvent.PowerIn)
        assertEquals(Phase.Joining, d.phase)
    }

    // ---- screen off ----

    @Test fun screenOffWhileTheDashIsConnectedWakesTheScreen() {
        val d = Drive().rideUp(); d.clear()
        d.send(RideEvent.ScreenOff)
        assertTrue(d.did(RideEffect.WakeScreen))
    }

    @Test fun screenOffWithNoDashDoesNotWakeTheScreen() {
        val d = Drive().send(RideEvent.Boot, RideEvent.WifiFound(net)); d.clear()
        d.send(RideEvent.ScreenOff)
        assertFalse(d.did(RideEffect.WakeScreen))
    }

    @Test fun theWakeLockIsReleasedWhenTheDashGoes() {
        val d = Drive().rideUp(); d.clear()
        d.send(RideEvent.DashEnded("closed", false))
        assertTrue(d.did(RideEffect.ReleaseWake))
        d.clear(); d.send(RideEvent.ScreenOff)
        assertFalse("no dash, no wake", d.did(RideEffect.WakeScreen))
    }

    // ---- idempotence ----

    @Test fun duplicateEventsChangeNothing() {
        val d = Drive().rideUp(); d.clear()
        d.send(RideEvent.DashRegistered(), RideEvent.WifiFound(net), RideEvent.DashReachable(net, "h", 1))
        assertTrue(d.fx.isEmpty()); assertEquals(Phase.Streaming, d.phase)
    }

    // ---- the USB cable (it wins over Wi-Fi) ----

    @Test fun cablePluggedInWhileJoiningWifi_startsCarPlayWithoutADial() {
        val d = Drive().send(RideEvent.Boot)
        assertEquals(Phase.Joining, d.phase)
        d.send(RideEvent.DashRegistered(cable = true))
        assertEquals(Phase.Registered, d.phase)
        assertTrue(d.did(RideEffect.StartCarPlay)); assertTrue(d.did(RideEffect.AcquireWake))
    }

    @Test fun wifiOnlyRegistrationIsStillIgnoredWhileJoining() {
        val d = Drive().send(RideEvent.Boot)
        d.send(RideEvent.DashRegistered())
        assertEquals(Phase.Joining, d.phase); assertFalse(d.did(RideEffect.StartCarPlay))
    }

    @Test fun onTheCable_theBikeWifiGoingDoesNotStopCarPlay() {
        val d = Drive().send(RideEvent.Boot, RideEvent.WifiFound(net), RideEvent.DashRegistered(cable = true))
        d.clear()
        d.send(RideEvent.WifiLost(net), RideEvent.DashStreaming)
        assertEquals(Phase.Streaming, d.phase)
        assertFalse(d.did(RideEffect.StopCarPlay)); assertFalse(d.did(RideEffect.DashStop))
    }

    @Test fun cableOut_withTheBikeWifiJoined_dialsWifiAtOnceAndRunsTheGrace() {
        val d = Drive().send(RideEvent.Boot, RideEvent.DashRegistered(cable = true), RideEvent.WifiFound(net))
        d.clear()
        d.send(RideEvent.DashEnded("cable out", networkGone = true))
        assertEquals(Phase.Dialling, d.phase)
        assertTrue(d.did(RideEffect.Dial(net)))
        assertTrue(d.did(RideEffect.SetTimer(TimerId.Grace, Ride.GRACE_MILLIS)))
        assertFalse("CarPlay stays through the grace", d.did(RideEffect.StopCarPlay))

        d.send(RideEvent.DashReachable(net, "192.168.0.1", 12345), RideEvent.DashRegistered())
        assertEquals(Phase.Registered, d.phase)
        assertTrue(d.did(RideEffect.CancelTimer(TimerId.Grace)))
    }

    @Test fun cableOut_withoutWifi_goesBackToJoiningAndRunsTheGrace() {
        val d = Drive().send(RideEvent.Boot, RideEvent.DashRegistered(cable = true))
        d.clear()
        d.send(RideEvent.DashEnded("cable out", networkGone = false))
        assertEquals(Phase.Joining, d.phase)
        assertTrue(d.did(RideEffect.RetryWifiNow(hurry = true)))
        assertTrue(d.did(RideEffect.SetTimer(TimerId.Grace, Ride.GRACE_MILLIS)))

        d.send(RideEvent.Timer(TimerId.Grace))
        assertTrue("no dash for the whole grace: the bike is off", d.did(RideEffect.StopCarPlay))
    }

    @Test fun cablePluggedInMidRideOverWifi_thenWifiGoes_carPlayStays() {
        val d = Drive().rideUp()
        d.send(RideEvent.DashRegistered(cable = true)); d.clear()
        d.send(RideEvent.WifiLost(net))
        assertFalse(d.did(RideEffect.StopCarPlay)); assertFalse(d.did(RideEffect.DashStop))
        assertEquals(Phase.Streaming, d.phase)
    }

    // ---- screen on while joining ----

    @Test fun screenOnWhileJoiningRetriesWifiNow() {
        val d = Drive().send(RideEvent.Boot); d.clear()
        d.send(RideEvent.ScreenOn)
        assertTrue(d.did(RideEffect.RetryWifiNow(hurry = false)))
    }

    @Test fun screenOnWhenOffOrStreamingDoesNothing() {
        val off = Drive(Ride.initial(autoStart = false, riderStopped = true)).send(RideEvent.ScreenOn)
        assertTrue(off.fx.isEmpty())

        val streaming = Drive().rideUp(); streaming.clear()
        streaming.send(RideEvent.ScreenOn)
        assertTrue(streaming.fx.isEmpty())
    }
}
