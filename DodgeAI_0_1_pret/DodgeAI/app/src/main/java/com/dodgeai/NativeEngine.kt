package com.dodgeai

object NativeEngine {
    init { System.loadLibrary("dodgeai") }
    external fun processRgba(
        rgba: ByteArray, width: Int, height: Int, rowStride: Int,
        playerX: Float, playerY: Float, manualX: Float, manualY: Float,
        deltaSeconds: Float
    ): FloatArray
    external fun reset()
}
