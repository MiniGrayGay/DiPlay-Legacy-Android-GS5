package com.shilapi.xcertplay.transport

import org.junit.Assert.assertEquals
import org.junit.Test

class UsbSyncReadLengthTest {
    @Test fun aSynchronousReadAsksForOnePacket() {
        assertEquals(512, usbSyncReadLength(512, USBFS_BULK_URB_CEILING_BYTES))
        assertEquals(64, usbSyncReadLength(64, USBFS_BULK_URB_CEILING_BYTES))
    }

    @Test fun anImplausiblePacketSizeFallsBackToTheHighSpeedPacket() {
        assertEquals(512, usbSyncReadLength(0, USBFS_BULK_URB_CEILING_BYTES))
        assertEquals(512, usbSyncReadLength(65_536, USBFS_BULK_URB_CEILING_BYTES))
    }

    @Test fun neverMoreThanTheBuffer() = assertEquals(256, usbSyncReadLength(512, 256))
}
