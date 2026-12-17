package com.shounak.localmeshai.ai.tools

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ImageGenerationToolTest {
    private val sdLike = ImageEngineLimits(
        sizes = listOf("256x256", "384x384", "512x512"),
        defaultSize = "512x512",
        steps = 1..20,
        defaultSteps = 4,
        supportsNegativePrompt = true
    )
    private val fixedGraph = ImageEngineLimits(
        sizes = listOf("512x512"),
        defaultSize = "512x512",
        steps = null,
        defaultSteps = 1,
        supportsNegativePrompt = false
    )

    private fun parsed(json: String, limits: ImageEngineLimits = sdLike): ImageRequest? =
        (ImageRequestParser.parse(json, limits) as? ImageRequestParser.Result.Ok)?.request

    private fun invalid(json: String, limits: ImageEngineLimits = sdLike): String =
        (ImageRequestParser.parse(json, limits) as? ImageRequestParser.Result.Invalid)?.message
            ?: throw AssertionError("Expected an invalid request for $json")

    @Test fun defaultsUseDefaultSizeAndStepsWhenOmitted() {
        val request = parsed("""{"prompt":"a red fox in snow"}""")!!
        assertEquals("a red fox in snow", request.prompt)
        assertEquals("", request.negativePrompt)
        assertEquals(512, request.width)
        assertEquals(512, request.height)
        assertEquals(4, request.steps)
    }

    @Test fun promptIsTrimmedAndRequired() {
        assertEquals("sunset", parsed("""{"prompt":"  sunset  "}""")!!.prompt)
        assertEquals("prompt must be a string", invalid("""{}"""))
        assertEquals("prompt cannot be blank", invalid("""{"prompt":"   "}"""))
        assertEquals("prompt must be a string", invalid("""{"prompt":42}"""))
        val tooLong = """{"prompt":"${"a".repeat(ImageGenerationTool.MAX_PROMPT_CHARS + 1)}"}"""
        assertTrue(invalid(tooLong).startsWith("prompt exceeds"))
    }

    @Test fun invalidJsonIsReported() {
        assertEquals("Invalid JSON arguments", invalid("{not json"))
    }

    @Test fun supportedSizesAreAcceptedAndNormalised() {
        assertEquals(256, parsed("""{"prompt":"x","size":"256x256"}""")!!.width)
        assertEquals(384, parsed("""{"prompt":"x","size":"384X384"}""")!!.height)
        assertEquals(512, parsed("""{"prompt":"x","size":" 512*512 "}""")!!.width)
    }

    @Test fun unsupportedSizeIsRejectedWithTheSupportedList() {
        val message = invalid("""{"prompt":"x","size":"1024x1024"}""")
        assertTrue(message, message.startsWith("size 1024x1024 is not supported"))
        assertTrue(message, message.endsWith("256x256, 384x384, 512x512"))
        assertTrue(invalid("""{"prompt":"x","size":"big"}""").startsWith("size must look like"))
        assertEquals("size must be a string", invalid("""{"prompt":"x","size":512}"""))
    }

    @Test fun fixedSizeEngineRejectsAnyOtherSize() {
        assertNotNull(parsed("""{"prompt":"x","size":"512x512"}""", fixedGraph))
        assertTrue(invalid("""{"prompt":"x","size":"256x256"}""", fixedGraph).contains("Supported sizes: 512x512"))
    }

    @Test fun stepsAreClampedToTheEngineRange() {
        assertEquals(20, parsed("""{"prompt":"x","steps":999}""")!!.steps)
        assertEquals(1, parsed("""{"prompt":"x","steps":0}""")!!.steps)
        assertEquals(1, parsed("""{"prompt":"x","steps":-5}""")!!.steps)
        assertEquals(7, parsed("""{"prompt":"x","steps":"7"}""")!!.steps)
        assertEquals(3, parsed("""{"prompt":"x","steps":2.6}""")!!.steps)
    }

    @Test fun invalidStepsAreRejected() {
        assertEquals("steps must be a whole number", invalid("""{"prompt":"x","steps":"many"}"""))
        assertEquals("steps must be a whole number", invalid("""{"prompt":"x","steps":true}"""))
    }

    @Test fun enginesWithoutAStepCountIgnoreSteps() {
        assertNull(parsed("""{"prompt":"x","steps":50}""", fixedGraph)!!.steps)
    }

    @Test fun negativePromptIsOptionalAndTrimmed() {
        assertEquals("blurry", parsed("""{"prompt":"x","negative_prompt":" blurry "}""")!!.negativePrompt)
        assertEquals("must be a string", invalid("""{"prompt":"x","negative_prompt":1}""").substringAfter("negative_prompt "))
    }

    @Test fun noModelMessageIsTheRelayableInstallHint() {
        assertEquals("No image model is installed. Install one from Model Manager → Image.", ImageGenerationTool.NO_MODEL_MESSAGE)
    }

    @Test fun memoryPolicyRefusesLowRamAndChatBusyDevices() {
        assertEquals(ImageMemoryPolicy.LOW_RAM_MESSAGE, ImageMemoryPolicy.refusal(6.0, chatLoaded = false, enforceRamFloor = true))
        assertNull(ImageMemoryPolicy.refusal(6.0, chatLoaded = false, enforceRamFloor = false))
        assertEquals(ImageMemoryPolicy.CHAT_BUSY_MESSAGE, ImageMemoryPolicy.refusal(8.0, chatLoaded = true, enforceRamFloor = true))
        assertNull(ImageMemoryPolicy.refusal(8.0, chatLoaded = false, enforceRamFloor = true))
        assertNull(ImageMemoryPolicy.refusal(12.0, chatLoaded = true, enforceRamFloor = true))
    }

    @Test fun schemaDeclaresPromptAsTheOnlyRequiredArgument() {
        val json = JSONObject(ImageGenerationTool.schemaJson())
        assertEquals("generate_image", json.getString("name"))
        assertEquals(ImageGenerationTool.NAME, json.getString("name"))
        val parameters = json.getJSONObject("parameters")
        assertEquals("object", parameters.getString("type"))
        assertFalse(parameters.getBoolean("additionalProperties"))
        assertEquals(listOf("prompt"), parameters.getJSONArray("required").let { array -> (0 until array.length()).map { array.getString(it) } })
        val properties = parameters.getJSONObject("properties")
        assertEquals(setOf("prompt", "negative_prompt", "size", "steps"), properties.keys().asSequence().toSet())
        assertEquals("integer", properties.getJSONObject("steps").getString("type"))
        assertEquals("512x512", properties.getJSONObject("size").getString("default"))
        assertTrue(json.getString("description").contains("English"))
    }
}
