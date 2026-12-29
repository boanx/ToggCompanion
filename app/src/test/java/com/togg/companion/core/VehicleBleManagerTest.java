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
}
