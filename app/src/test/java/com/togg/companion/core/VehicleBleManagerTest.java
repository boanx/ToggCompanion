package com.togg.companion.core;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class VehicleBleManagerTest {
    @Test public void transportReadinessDoesNotAuthorizeUnverifiedLiveCommands() {
        assertTrue(VehicleBleManager.isGattReady(false, VehicleBleManager.ConnectionState.CONNECTED, true));
        assertNotNull(VehicleBleManager.getCommandAccessError(false, false));
        assertNull(VehicleBleManager.getCommandAccessError(true, false));
        assertNull(VehicleBleManager.getCommandAccessError(false, true));
    }
    @Test public void liveConnectionWithoutGattCharacteristicIsNotReadyAndHasHelpfulError() {
        assertFalse(VehicleBleManager.isGattReady(false, VehicleBleManager.ConnectionState.CONNECTED, false));
        String error = VehicleBleManager.getCommandGattError(false);
        assertNotNull(error);
        assertTrue(error.contains("Smart Access BLE GATT"));
        assertTrue(error.contains("beacon"));
    }

    @Test public void demoModeRemainsReadyWithoutPhysicalGatt() {
        assertTrue(VehicleBleManager.isGattReady(true, VehicleBleManager.ConnectionState.CONNECTED, false));
        assertNull(VehicleBleManager.getCommandGattError(true));
    }

    @Test public void liveGattRequiresConnectedStateAndWriteCharacteristic() {
        assertTrue(VehicleBleManager.isGattReady(false, VehicleBleManager.ConnectionState.CONNECTED, true));
        assertFalse(VehicleBleManager.isGattReady(false, VehicleBleManager.ConnectionState.CONNECTING, true));
    }

    @Test public void dualChannelRoutingSeparatesSession2413AndStatus2415Frames() {
        byte[] certReq = SmartAccessProtocol.initialRequest(SmartAccessProtocol.REQUEST_USER_CERTIFICATE);
        byte[] challengeReq = SmartAccessProtocol.initialRequest(SmartAccessProtocol.REQUEST_SIGNED_CHALLENGE);
        byte[] cmdReq = SmartAccessProtocol.initialRequest(SmartAccessProtocol.REQUEST_APP_USER_CMD);
        byte[] statusReq = SmartAccessProtocol.initialRequest(SmartAccessProtocol.REQUEST_SAM_APP_STATUS);
        byte[] statusData = new byte[]{(byte) SmartAccessProtocol.SAM_APP_STATUS_MSG, 1, 0, 1, 0, 85, 0, 85};

        assertFalse(VehicleBleManager.isStatusChannelFrame(certReq));
        assertFalse(VehicleBleManager.isStatusChannelFrame(challengeReq));
        assertFalse(VehicleBleManager.isStatusChannelFrame(cmdReq));
        assertTrue(VehicleBleManager.isStatusChannelFrame(statusReq));
        assertTrue(VehicleBleManager.isStatusChannelFrame(statusData));

        // When 2413 notifies, duplicate non-status echoes on 2415 are suppressed, while 0x26/0x14 pass.
        assertFalse(VehicleBleManager.shouldAcceptIncomingFrame(true, true, certReq));
        assertTrue(VehicleBleManager.shouldAcceptIncomingFrame(true, true, statusData));
        assertTrue(VehicleBleManager.shouldAcceptIncomingFrame(true, true, statusReq));
        assertTrue(VehicleBleManager.shouldAcceptIncomingFrame(false, true, certReq));
        // Fallback when 2413 does not notify: 2415 carries all frames.
        assertTrue(VehicleBleManager.shouldAcceptIncomingFrame(true, false, certReq));
    }

    @Test public void concurrentExternalSessionDetectedOnlyWhenStatusStreamsWithoutCommandResponses() {
        assertTrue(VehicleBleManager.isConcurrentExternalSessionLikely(false, 0, 4, 2500L));
        assertTrue(VehicleBleManager.isConcurrentExternalSessionLikely(false, 0, 10, 5000L));
        assertFalse(VehicleBleManager.isConcurrentExternalSessionLikely(true, 0, 10, 5000L));
        assertFalse(VehicleBleManager.isConcurrentExternalSessionLikely(false, 1, 10, 5000L));
        assertFalse(VehicleBleManager.isConcurrentExternalSessionLikely(false, 0, 3, 5000L));
        assertFalse(VehicleBleManager.isConcurrentExternalSessionLikely(false, 0, 10, 2499L));
    }

    @Test public void connectSettleGuardWaitsForClosingGattAndPostCloseWindow() {
        assertTrue(VehicleBleManager.computeConnectDelayMs(true, 5000L, 0L) == 100L);
        assertTrue(VehicleBleManager.computeConnectDelayMs(true, 5000L, 4950L) == 100L);
        assertTrue(VehicleBleManager.computeConnectDelayMs(false, 5000L, 0L) == 0L);
        assertTrue(VehicleBleManager.computeConnectDelayMs(false, 5050L, 5000L)
                == VehicleBleManager.POST_CLOSE_CONNECT_SETTLE_MS - 50L);
        assertTrue(VehicleBleManager.computeConnectDelayMs(false,
                5000L + VehicleBleManager.POST_CLOSE_CONNECT_SETTLE_MS, 5000L) == 0L);
        assertTrue(VehicleBleManager.computeConnectDelayMs(false, 5500L, 5000L) == 0L);
        assertTrue(VehicleBleManager.computeConnectDelayMs(false, 4990L, 5000L) == 0L);
    }

    @Test public void backgroundReleaseFreesOnlyIdleUnauthenticatedLiveGatt() {
        assertTrue(VehicleBleManager.shouldReleaseInBackground(false, false,
                VehicleBleManager.AccessState.TRANSPORT_READY, true));
        assertTrue(VehicleBleManager.shouldReleaseInBackground(false, false,
                VehicleBleManager.AccessState.DISCONNECTED, true));
        assertTrue(VehicleBleManager.shouldReleaseInBackground(false, false,
                VehicleBleManager.AccessState.ERROR, true));

        assertFalse(VehicleBleManager.shouldReleaseInBackground(false, false,
                VehicleBleManager.AccessState.TRANSPORT_READY, false));
        assertFalse(VehicleBleManager.shouldReleaseInBackground(true, false,
                VehicleBleManager.AccessState.TRANSPORT_READY, true));
        assertFalse(VehicleBleManager.shouldReleaseInBackground(false, true,
                VehicleBleManager.AccessState.READY, true));
        assertFalse(VehicleBleManager.shouldReleaseInBackground(false, false,
                VehicleBleManager.AccessState.AUTHENTICATING, true));
        assertFalse(VehicleBleManager.shouldReleaseInBackground(false, false,
                VehicleBleManager.AccessState.COMMAND_PENDING, true));
        assertFalse(VehicleBleManager.shouldReleaseInBackground(false, false,
                VehicleBleManager.AccessState.PREPARING_KEY, true));
        assertFalse(VehicleBleManager.shouldReleaseInBackground(false, false,
                VehicleBleManager.AccessState.FETCHING_CERTIFICATE, true));
    }

    @Test public void statusPollOnlyRequestsWhenIdleAndStreamQuietForEightSeconds() {
        assertFalse(VehicleBleManager.shouldRequestStatusPoll(10000L, 9500L, false, false, true));
        assertFalse(VehicleBleManager.shouldRequestStatusPoll(17999L, 10000L, false, false, true));
        assertTrue(VehicleBleManager.shouldRequestStatusPoll(18000L, 10000L, false, false, true));
        assertFalse(VehicleBleManager.shouldRequestStatusPoll(20000L, 10000L, true, false, true));
        assertFalse(VehicleBleManager.shouldRequestStatusPoll(20000L, 10000L, false, true, true));
        assertFalse(VehicleBleManager.shouldRequestStatusPoll(20000L, 10000L, false, false, false));
    }

    @Test public void signedStatusDiagnosticIncludesRawRangeDoorWindowBytesAndCounter() {
        byte[] payload = new byte[85];
        payload[0] = 1;
        payload[1] = 1;
        payload[2] = 2; // OPEN
        payload[3] = 0;
        payload[4] = 1;
        payload[5] = 0;
        payload[6] = 0;
        payload[7] = 0;
        payload[8] = 1; // FL window raw byte
        payload[9] = 2;
        payload[10] = 0;
        payload[11] = 0;
        payload[12] = 1;
        payload[13] = 0;
        payload[14] = 3; // ON
        payload[15] = 101;
        SmartAccessProtocol.SignedStatus signed = SmartAccessProtocol.decodeSignedStatus(payload);
        String line = VehicleBleManager.formatSignedStatusDiagnostic(signed.status, signed.counter);
        assertTrue(line.equals("SIGNED_STATUS lock=OPEN trunk=false power=ON range=1/1/1/0 doors=0/1/0/0 win=1/2/0/0 cnt=101"));
    }
}
