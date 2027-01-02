package com.shounak.localmeshai.utils

import android.system.Os

/**
 * ggml installs a process-wide std::terminate handler when libsolus_llama.so or libsolus_sd.so loads. An uncaught
 * C++ exception from any other native library (LiteRT, ONNX Runtime) then ends in that handler, whose backtrace
 * attempt hides the real message and shows the abort as coming from libsolus_llama.so with the text "crash".
 * GGML_NO_BACKTRACE makes ggml skip installing it, so the default handler aborts with
 * "terminating with uncaught exception of type ...: <what()>" and the crash report names the real failure.
 * It must be set before the ggml library loads.
 */
object NativeTerminateHandling {
    fun keepOriginalAbortMessage() {
        try {
            Os.setenv("GGML_NO_BACKTRACE", "1", false)
        } catch (_: Throwable) {
            // Host JVM unit tests have no android.system.Os.
        }
    }
}
