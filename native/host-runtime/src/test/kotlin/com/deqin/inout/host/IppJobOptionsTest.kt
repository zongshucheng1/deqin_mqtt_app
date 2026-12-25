package com.deqin.inout.host.printing

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Offline wire fixtures and policy regression; these tests never open a network connection. */
class IppJobOptionsTest {
    private val a4 = "iso_a4_210x297mm"
    private val pwg = "image/pwg-raster"

    @Test
    fun fieldFixtureSeparatesPwgDocumentDpiFromJobResolution() {
        val capabilities = fixture("capabilities")
        assertTrue(capabilities.isSuccessful())
        assertTrue(pwg in capabilities.strings("document-format-supported", IppCodec.PRINTER))
        assertFalse("The field printer did not advertise PDF", "application/pdf" in
            capabilities.strings("document-format-supported", IppCodec.PRINTER))
        assertEquals(listOf(600), capabilities.values("printer-resolution-supported", IppCodec.PRINTER)
            .mapNotNull { it.squareDpi() })
        assertEquals(setOf(300, 600), capabilities.values("pwg-raster-document-resolution-supported", IppCodec.PRINTER)
            .mapNotNull { it.squareDpi() }.toSet())
        assertTrue(capabilities.values("number-up-supported", IppCodec.PRINTER).isEmpty())
        assertFalse("number-up" in capabilities.strings("job-creation-attributes-supported", IppCodec.PRINTER))

        val options = IppJobOptions.build(capabilities, a4, pwg, 300, 1)
        assertFalse(options.any { it.name == "number-up" })
        assertFalse("A 600 DPI output-quality option is not a 300 DPI document requirement",
            options.any { it.name == "printer-resolution" })
        assertRequiredA4AndSimplex(options)
    }

    @Test
    fun generatedJobFieldsMatchTheValidateRequestThatSucceededOnFieldPrinter() {
        val passed = fixture("fixed-options-validate-request")
        assertEquals("Captured operation must be Validate-Job, never Print-Job", 0x0004, passed.status)
        assertEquals(0, fixture("fixed-options-validate-response").status)
        val options = IppJobOptions.build(fixture("capabilities"), a4, pwg, 300, 1)
        // Request ID, job name and requesting user are operation attributes, not this comparison.
        assertEquals(canonicalJobFields(passed), canonicalJobFields(asJobResponse(options)))
    }

    @Test
    fun advertisedMatchingOptionsAreSentWithCorrectIppTags() {
        val capabilities = matchingCapabilities()
        val options = IppJobOptions.build(capabilities, a4, pwg, 300, 2)
        val wire = asJobResponse(options)
        assertEquals(2, wire.firstInt("copies", IppCodec.JOB))
        assertEquals(1, wire.firstInt("number-up", IppCodec.JOB))
        val orientation = wire.values("orientation-requested", IppCodec.JOB).single()
        assertEquals(IppCodec.ENUM, orientation.tag)
        assertEquals(3, orientation.integer())
        val resolution = wire.values("printer-resolution", IppCodec.JOB).single()
        assertEquals(IppCodec.RESOLUTION, resolution.tag)
        assertEquals(300, resolution.squareDpi())
        assertEquals(3, resolution.bytes[8].toInt())
        assertRequiredA4AndSimplex(options)
    }

    @Test
    fun jobResolutionRequiresExplicitCreationSupportAndExactDpiUnits() {
        val matching = matchingCapabilities()
        val withoutCreation = matching.copy(attributes = matching.attributes.filterNot {
            it.group == IppCodec.PRINTER && it.name == "job-creation-attributes-supported"
        })
        assertFalse(IppJobOptions.build(withoutCreation, a4, pwg, 300, 1)
            .any { it.name == "printer-resolution" })
        val withoutPermission = replacePrinterAttributes(matching, IppCodec.text(
            "job-creation-attributes-supported", IppCodec.KEYWORD, "copies", "media", "sides"))
        assertFalse(IppJobOptions.build(withoutPermission, a4, pwg, 300, 1)
            .any { it.name == "printer-resolution" })
        // 118 dpcm is near 300 DPI, but is not an exact 300x300 unit-3 resolution.
        val dpcm = IppCodec.Attribute("printer-resolution-supported", IppCodec.RESOLUTION,
            listOf(ByteBuffer.allocate(9).putInt(118).putInt(118).put(4.toByte()).array()))
        assertFalse(IppJobOptions.build(replacePrinterAttributes(matching, dpcm), a4, pwg, 300, 1)
            .any { it.name == "printer-resolution" })
        val nonSquare = IppCodec.Attribute("printer-resolution-supported", IppCodec.RESOLUTION,
            listOf(ByteBuffer.allocate(9).putInt(300).putInt(600).put(3.toByte()).array()))
        assertFalse(IppJobOptions.build(replacePrinterAttributes(matching, nonSquare), a4, pwg, 300, 1)
            .any { it.name == "printer-resolution" })
    }

    @Test
    fun creationListAndSupportedValuesBothGateOptionalLayoutHints() {
        val matching = matchingCapabilities()
        val forbidden = replacePrinterAttributes(matching, IppCodec.text(
            "job-creation-attributes-supported", IppCodec.KEYWORD, "copies", "media", "sides"))
        val limited = IppJobOptions.build(forbidden, a4, pwg, 300, 1)
        assertFalse(limited.any { it.name == "number-up" || it.name == "orientation-requested" })

        val unknownCreation = matching.copy(attributes = matching.attributes.filterNot {
            it.group == IppCodec.PRINTER && it.name == "job-creation-attributes-supported"
        })
        val compatible = IppJobOptions.build(unknownCreation, a4, pwg, 300, 1)
        assertTrue(compatible.any { it.name == "number-up" })
        assertTrue(compatible.any { it.name == "orientation-requested" })
        assertFalse(compatible.any { it.name == "printer-resolution" })

        val noOneUp = replacePrinterAttributes(matching, IppCodec.integer("number-up-supported", 2))
        assertFalse(IppJobOptions.build(noOneUp, a4, pwg, 300, 1).any { it.name == "number-up" })
    }

    @Test
    fun knownMultiPageDefaultAndUnsupportedPwgOrMediaFailClosed() {
        val unsafeDefault = replacePrinterAttributes(fixture("capabilities"),
            IppCodec.integer("number-up-default", 2))
        expectIOException { IppJobOptions.build(unsafeDefault, a4, pwg, 300, 1) }
        expectIOException { IppJobOptions.build(fixture("capabilities"), "na_letter_8.5x11in", pwg, 300, 1) }
        expectIOException { IppJobOptions.build(fixture("capabilities"), a4, pwg, 150, 1) }
        // Do not silently replace a requested document DPI with the printer's job-quality DPI.
        val missingRaster300 = replacePrinterAttributes(fixture("capabilities"),
            IppCodec.resolution("pwg-raster-document-resolution-supported", 600))
        expectIOException { IppJobOptions.build(missingRaster300, a4, pwg, 300, 1) }
    }

    @Test
    fun collectionFallbackAlwaysRequestsExactA4AndOneSided() {
        val options = IppJobOptions.build(fixture("capabilities"), null, pwg, 300, 1)
        val wire = asJobResponse(options)
        val media = wire.values("media-col", IppCodec.JOB).single()
        val size = media.members.getValue("media-size").single()
        assertEquals(21000, size.members.getValue("x-dimension").single().integer())
        assertEquals(29700, size.members.getValue("y-dimension").single().integer())
        assertEquals(listOf("one-sided"), wire.strings("sides", IppCodec.JOB))
    }

    @Test
    fun capturedOptionalRejectionReducesToCapturedSuccessfulOptionsOnlyOnce() {
        val oldValidation = fixture("old-options-validate-response")
        assertEquals(0x040b, oldValidation.status)
        assertEquals(setOf("number-up", "printer-resolution"), oldValidation.attributes
            .filter { it.group == IppCodec.UNSUPPORTED }.map { it.name }.toSet())
        val oldOptions = jobAttributes(fixture("old-options-validate-request"))
        val originalWire = canonicalJobFields(asJobResponse(oldOptions))
        val reduced = IppJobOptions.withoutRejectedOptional(oldOptions, oldValidation)
        assertNotNull(reduced)
        val retried = requireNotNull(reduced)
        assertEquals(canonicalJobFields(fixture("fixed-options-validate-request")),
            canonicalJobFields(asJobResponse(retried)))
        assertRequiredA4AndSimplex(retried)
        assertNull("A second identical rejection cannot remove further parameters",
            IppJobOptions.withoutRejectedOptional(retried, oldValidation))
        assertEquals("Reduction must not mutate the original request", originalWire,
            canonicalJobFields(asJobResponse(oldOptions)))
    }

    @Test
    fun criticalOrAmbiguousValidationFailuresCannotAuthorizeReducedRequest() {
        val options = IppJobOptions.build(matchingCapabilities(), a4, pwg, 300, 1)
        for (name in listOf("media", "media-col", "sides", "copies", "orientation-requested")) {
            assertNull("Required option $name must not be dropped",
                IppJobOptions.withoutRejectedOptional(options, rejection(0x040b, "number-up", name)))
        }
        assertNull(IppJobOptions.withoutRejectedOptional(options, rejection(0x040b)))
        assertNull(IppJobOptions.withoutRejectedOptional(options, rejection(0x0400, "number-up")))
        assertNull(IppJobOptions.withoutRejectedOptional(options, rejection(0, "number-up")))
        val notUnsupportedGroup = rejection(0x040b, "number-up").let { response ->
            response.copy(attributes = response.attributes.map {
                if (it.group == IppCodec.UNSUPPORTED) it.copy(group = IppCodec.JOB) else it
            })
        }
        assertNull(IppJobOptions.withoutRejectedOptional(options, notUnsupportedGroup))
        // A rejected field not present in this request is not permission to retry a different job.
        val fieldOptions = IppJobOptions.build(fixture("capabilities"), a4, pwg, 300, 1)
        assertNull(IppJobOptions.withoutRejectedOptional(fieldOptions, rejection(0x040b, "number-up")))
        assertRequiredA4AndSimplex(options)
    }

    @Test
    fun pdfAndJpegDoNotBorrowRasterInputDpiAsJobOutputResolution() {
        for (mime in listOf("application/pdf", "image/jpeg")) {
            val options = IppJobOptions.build(matchingCapabilities(), a4, mime, 300, 1)
            assertFalse(options.any { it.name == "printer-resolution" })
            assertRequiredA4AndSimplex(options)
        }
    }

    private fun fixture(name: String): IppCodec.Response {
        val path = "/ipp/brother-dcp-t426w-capabilities.ipp".takeIf { name == "capabilities" }
            ?: "/ipp/brother-$name.ipp"
        val bytes = requireNotNull(javaClass.getResourceAsStream(path)) { "Missing $path" }.use { it.readBytes() }
        return IppCodec.response(bytes, ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).getInt(4))
    }

    private fun matchingCapabilities(): IppCodec.Response {
        val capabilities = fixture("capabilities")
        val creation = capabilities.strings("job-creation-attributes-supported", IppCodec.PRINTER)
            .plus("number-up").distinct().toTypedArray()
        return replacePrinterAttributes(capabilities,
            IppCodec.text("job-creation-attributes-supported", IppCodec.KEYWORD, *creation),
            IppCodec.resolution("printer-resolution-supported", 300),
            IppCodec.Attribute("number-up-supported", IppCodec.RANGE,
                listOf(ByteBuffer.allocate(8).putInt(1).putInt(16).array())))
    }

    private fun replacePrinterAttributes(base: IppCodec.Response, vararg attributes: IppCodec.Attribute): IppCodec.Response {
        val changed = attributes.map { it.name }.toSet()
        val extra = wireResponse(0, IppCodec.PRINTER, attributes.toList()).attributes
            .filter { it.group == IppCodec.PRINTER }
        return base.copy(attributes = base.attributes.filterNot {
            it.group == IppCodec.PRINTER && it.name in changed
        } + extra)
    }

    private fun asJobResponse(options: List<IppCodec.Attribute>) = wireResponse(0, IppCodec.JOB, options)

    private fun rejection(status: Int, vararg names: String): IppCodec.Response =
        wireResponse(status, IppCodec.UNSUPPORTED, names.map {
            IppCodec.Attribute(it, 0x10, listOf(byteArrayOf()))
        })

    private fun wireResponse(status: Int, group: Int, attributes: List<IppCodec.Attribute>): IppCodec.Response =
        IppCodec.response(IppCodec.request(status, 17, listOf(
            IppCodec.Group(IppCodec.OPERATION, listOf(IppCodec.text("attributes-charset", IppCodec.CHARSET, "utf-8"))),
            IppCodec.Group(group, attributes)
        )), 17)

    private fun jobAttributes(response: IppCodec.Response): List<IppCodec.Attribute> = response.attributes
        .filter { it.group == IppCodec.JOB }
        .map { IppCodec.Attribute(it.name, it.value.tag, listOf(it.value.bytes)) }

    private fun canonicalJobFields(response: IppCodec.Response): Map<String, List<String>> = response.attributes
        .filter { it.group == IppCodec.JOB }.groupBy { it.name }
        .mapValues { (_, fields) -> fields.map { field ->
            field.value.tag.toString() + ":" + field.value.bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
        }.sorted() }

    private fun assertRequiredA4AndSimplex(options: List<IppCodec.Attribute>) {
        val wire = asJobResponse(options)
        assertEquals(listOf(a4), wire.strings("media", IppCodec.JOB))
        assertEquals(listOf("one-sided"), wire.strings("sides", IppCodec.JOB))
    }

    private fun expectIOException(block: () -> Unit) {
        try { block(); fail("Unsafe job options were accepted") } catch (_: IOException) { }
    }
}

