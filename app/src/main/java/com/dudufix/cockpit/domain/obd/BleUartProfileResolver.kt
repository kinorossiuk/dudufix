package com.dudufix.cockpit.domain.obd

import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import java.util.UUID

data class BleUartChannel(
    val serviceUuid: UUID,
    val writeCharacteristic: BluetoothGattCharacteristic,
    val notifyCharacteristic: BluetoothGattCharacteristic
)

/**
 * Resolves known and generic BLE UART GATT channels used by DUDU Wireless OBD and ELM327 BLE dongles.
 */
object BleUartProfileResolver {
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")

    private data class KnownProfile(
        val service: UUID,
        val writeChar: UUID,
        val notifyChar: UUID
    )

    private val KNOWN_PROFILES = listOf(
        // Common ELM327 BLE / DUDU BLE transparent UART (FFF0)
        KnownProfile(
            service = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb"),
            writeChar = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb"),
            notifyChar = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
        ),
        // HM-10 / JDY / FFE0 single-characteristic UART
        KnownProfile(
            service = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb"),
            writeChar = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb"),
            notifyChar = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
        ),
        // Nordic UART Service (NUS)
        KnownProfile(
            service = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e"),
            writeChar = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e"),
            notifyChar = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
        ),
        // Vgate / iCar / standard 18F0 BLE OBD
        KnownProfile(
            service = UUID.fromString("000018f0-0000-1000-8000-00805f9b34fb"),
            writeChar = UUID.fromString("00002af1-0000-1000-8000-00805f9b34fb"),
            notifyChar = UUID.fromString("00002af0-0000-1000-8000-00805f9b34fb")
        )
    )

    private val STANDARD_GAP_GATT_SERVICES = setOf(
        UUID.fromString("00001800-0000-1000-8000-00805f9b34fb"),
        UUID.fromString("00001801-0000-1000-8000-00805f9b34fb"),
        UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")
    )

    private fun isWritable(characteristic: BluetoothGattCharacteristic): Boolean =
        (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
            (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0

    private fun isNotifiable(characteristic: BluetoothGattCharacteristic): Boolean =
        (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ||
            (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0

    fun resolve(services: List<BluetoothGattService>): BleUartChannel? {
        for (profile in KNOWN_PROFILES) {
            for (svc in services) {
                if (svc.uuid != profile.service) continue
                val writeChar = svc.getCharacteristic(profile.writeChar)
                val notifyChar = svc.getCharacteristic(profile.notifyChar)
                if (writeChar != null && notifyChar != null && isWritable(writeChar) && isNotifiable(notifyChar)) {
                    return BleUartChannel(svc.uuid, writeChar, notifyChar)
                }
            }
        }

        // Fallback: inspect non-standard GATT services for a writable + notifiable pair
        for (svc in services) {
            if (svc.uuid in STANDARD_GAP_GATT_SERVICES) continue
            val chars = svc.characteristics
            val notifyChar = chars.firstOrNull(::isNotifiable)
            val writeChar = chars.firstOrNull(::isWritable)
            if (writeChar != null && notifyChar != null) {
                return BleUartChannel(svc.uuid, writeChar, notifyChar)
            }
        }
        return null
    }
}
