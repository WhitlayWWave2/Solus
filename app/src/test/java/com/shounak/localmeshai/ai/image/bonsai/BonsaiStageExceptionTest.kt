package com.shounak.localmeshai.ai.image.bonsai

import com.shounak.localmeshai.ai.image.ImageGenerationDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BonsaiStageExceptionTest {
    @Test
    fun messageNamesTheStageAndTheRealCause() {
        val e = BonsaiStageException(BonsaiStage.Vae, "", IllegalArgumentException("byteSize output_0: graph 786432 != host 3072"), expected = false)
        assertEquals("Bonsai failed at: VAE decode — byteSize output_0: graph 786432 != host 3072", e.message)
        assertTrue(BonsaiDiagnostics.isBonsaiFailure(e.message))
    }

    @Test
    fun aMissingMessageIsNeverShownAsUnknownError() {
        val e = BonsaiStageException(BonsaiStage.Dit, "step 2/4", RuntimeException(), expected = false)
        assertTrue(e.message!!.contains("java.lang.RuntimeException (no message)"))
        val unknown = BonsaiStageException(BonsaiStage.TextEncoder, "", RuntimeException("unknown error"), expected = false)
        assertFalse(unknown.message!!.contains("unknown error"))
    }

    @Test
    fun breadcrumbTagsStayWithinTheStoreLimit() {
        BonsaiStage.entries.forEach { stage ->
            val tag = "bonsai_t2i_512:${stage.tag}_28of28"
            assertTrue("$tag too long", tag.length <= 48)
        }
    }

    @Test
    fun expectedFailuresAreNotFiledAsCrashes() {
        val missing = BonsaiStageException(BonsaiStage.FileCheck, "", BonsaiPipeline.MissingModels(listOf("dit.tflite")), expected = true)
        val broken = BonsaiStageException(BonsaiStage.Dit, "", IllegalStateException("x"), expected = false)
        assertTrue(ImageGenerationDiagnostics.isExpected(missing))
        assertFalse(ImageGenerationDiagnostics.isExpected(broken))
    }
}
