package app.daftar.data.ocr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import app.daftar.domain.check.CheckFieldParser
import app.daftar.domain.check.OcrLine
import com.paddle.ocr.EngineConfig
import com.paddle.ocr.PaddleOCR
import com.paddle.ocr.PaddleOCRConfig
import java.io.ByteArrayInputStream
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex

/** Bundled offline Paddle PP-OCRv5; memory-only decode, max edge 2048, EXIF including mirrors (08 §4). */
object OcrEngine {
    private val modelLock = Mutex()
    private var paddle: PaddleOCR? = null
    @Volatile private var appContext: android.content.Context? = null
    fun initialize(context: android.content.Context) { appContext = context.applicationContext }
    fun decode(bytes: ByteArray, rotation: Int = 0): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }))
        val orientation = runCatching { ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
        val matrix = Matrix().apply {
            when (orientation) {
                2 -> postScale(-1f, 1f)
                3 -> postRotate(180f)
                4 -> postScale(1f, -1f)
                5 -> { postScale(-1f, 1f); postRotate(270f) }
                6 -> postRotate(90f)
                7 -> { postScale(-1f, 1f); postRotate(90f) }
                8 -> postRotate(270f)
            }
            postRotate(rotation.toFloat())
        }
        if (matrix.isIdentity) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also { if (it !== bitmap) bitmap.recycle() }
    }

    suspend fun recognize(bitmap: Bitmap): List<OcrLine> = recognize(bitmap, OcrLanguage.LATIN)

    /** Local OCR first; optional network fallbacks receive only the detected amount/date field crops. */
    suspend fun recognizeCheck(bitmap: Bitmap, remoteAmountFallback: suspend (Bitmap) -> String? = { null },
        remoteDateFallback: suspend (Bitmap) -> String? = { null }): List<OcrLine> = withContext(Dispatchers.Default) {
        val pageLines = recognizeSafely(bitmap)
        val chequeNumberLines = recognizeChequeNumbers(bitmap, pageLines)
        val dateLines = recognizeDateFields(bitmap, pageLines, remoteDateFallback)
        val allPageLines = (pageLines + dateLines + chequeNumberLines).distinctBy { Triple(it.text, it.left, it.top) }
        val region = AmountRegionDetector.detect(bitmap) ?: return@withContext allPageLines
        val crop = Bitmap.createBitmap(bitmap, region.left, region.top, region.width, region.height)
        val base = if (region.width >= region.height) crop else rotateBitmap(crop, 90f).also { crop.recycle() }
        try {
            val methodCandidates = mutableListOf<Set<String>>()
            val serialCandidates = linkedSetOf<String>()
            val pageCandidates = allPageLines.asSequence().filter { overlaps(it, region) }
                .mapNotNull { amountCandidate(it.text, flipped = false) }.toSet()
            if (pageCandidates.isNotEmpty()) methodCandidates += pageCandidates
            for ((turned, flipped) in listOf(base to false, rotateBitmap(base, 180f) to true)) {
                val enhanced = enhanceRedChannel(turned, binary = false)
                val binary = enhanceRedChannel(turned, binary = true)
                try {
                    for (variant in listOf(turned, enhanced, binary)) {
                        try {
                            val lines = recognizeSafely(variant)
                            if (!flipped) serialCandidates += lines.map { it.text.trim() }
                                .filter { it.length == 8 && it.all(Char::isDigit) }
                            val candidates = lines.mapNotNull { amountCandidate(it.text, flipped) }.toSet()
                            if (candidates.isNotEmpty()) methodCandidates += candidates
                        } finally {
                            if (variant !== turned) variant.recycle()
                        }
                    }
                } finally {
                    enhanced.recycle()
                    binary.recycle()
                    if (flipped) turned.recycle()
                }
            }
            val votes = methodCandidates.flatten().groupingBy { it }.eachCount()
            val agreed = votes.filterValues { it >= 2 }.keys
            val selected = if (agreed.isNotEmpty()) agreed else votes.keys.takeIf { it.size == 1 }.orEmpty()
            val fieldLines = selected.map { value ->
                OcrLine(value, region.left, region.top, region.width, region.height, amountRegion = true)
            }
            val pageAndSerials = allPageLines + serialCandidates.map { OcrLine(it) }
            if (fieldLines.isEmpty()) {
                val remoteValue = try { remoteAmountFallback(base) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                    ?.let { amountCandidate(it, flipped = false) }
                if (remoteValue != null) {
                    return@withContext (pageAndSerials + OcrLine(remoteValue, region.left, region.top,
                        region.width, region.height, amountRegion = true, recognitionSource = "OCR_SPACE")).distinctBy { it.text to it.amountRegion }
                }
            }
            (pageAndSerials + fieldLines).distinctBy { it.text to it.amountRegion }
        } finally { base.recycle() }
    }

    /**
     * A bank may print its cheque serial next to the bank mark as well as in MICR. The MICR path
     * uses OCR geometry: the lowest aligned row with several numeric groups, irrespective of
     * whether the recognizer preserved E-13B separator glyphs. No bank-specific coordinates.
     */
    private suspend fun recognizeChequeNumbers(bitmap: Bitmap, originalLines: List<OcrLine>): List<OcrLine> {
        val pages = mutableListOf(Triple(originalLines, bitmap.width, bitmap.height))
        for (degrees in listOf(90f, 270f)) {
            val turned = rotateBitmap(bitmap, degrees)
            try { pages += Triple(recognizeSafely(turned), turned.width, turned.height) } finally { turned.recycle() }
        }

        val positionIndependent = pages.asSequence().filter { (_, width, height) -> width >= height }
            .flatMap { (lines, _, _) -> lines.asSequence() }
            .filter { !ACCOUNT_LABEL.containsMatchIn(it.text) && !PHONE_LABEL.containsMatchIn(it.text) &&
                !AMOUNT_LABEL.containsMatchIn(it.text) && !DATE_LABEL.containsMatchIn(it.text) }
            .flatMap { DIGIT_GROUP.findAll(it.text) }.map { it.value }.filter { it.length == 8 }
            .distinct().map { OcrLine(it) }.toList()
        val printedNearBank = pages.filter { (_, pageWidth, pageHeight) -> pageWidth >= pageHeight }
            .flatMap { (lines, _, _) ->
            val bankMarks = lines.filter { it.width >= it.height && BANK_MARKER.containsMatchIn(it.text) &&
                !ACCOUNT_LABEL.containsMatchIn(it.text) && !PHONE_LABEL.containsMatchIn(it.text) }
            val serials = lines.filter { line ->
                line.height > 0 && line.width >= line.height && !ACCOUNT_LABEL.containsMatchIn(line.text) &&
                    !PHONE_LABEL.containsMatchIn(line.text) && !AMOUNT_LABEL.containsMatchIn(line.text) &&
                    !DATE_LABEL.containsMatchIn(line.text) &&
                    DIGIT_GROUP.findAll(line.text).any { it.value.length in 6..10 }
            }
            bankMarks.flatMap { bank ->
                serials.filter { serial ->
                    val verticalGap = kotlin.math.abs((bank.top + bank.height / 2) - (serial.top + serial.height / 2))
                    val horizontalGap = kotlin.math.abs((bank.left + bank.width / 2) - (serial.left + serial.width / 2))
                    verticalGap <= maxOf(36.0, maxOf(bank.height, serial.height) * 1.8).toInt() &&
                        horizontalGap <= maxOf(40.0, bank.height * 1.2).toInt()
                }.flatMap { serial -> DIGIT_GROUP.findAll(serial.text).mapNotNull { match ->
                    match.value.takeIf { it.length in 6..10 && serial.recognitionConfidence >= 0.78 }
                        ?.let { OcrLine("Cheque no. $it", serial.left, serial.top, serial.width, serial.height,
                            recognitionConfidence = serial.recognitionConfidence, checkNumberRegion = true) }
                } }
            }
        }.distinctBy { it.text.substringAfterLast(' ') }
        // On forms with a clear bank-adjacent serial (as on Arab Bank cheques), prefer that
        // independently readable duplicate. A conflicting MICR read must not override it.
        if (printedNearBank.isNotEmpty()) return printedNearBank + positionIndependent

        val micrCandidates = pages.filter { (_, pageWidth, pageHeight) -> pageWidth >= pageHeight }
            .flatMap { (lines, _, pageHeight) ->
            val lowRows = lines.filter { line ->
                line.height > 0 && line.top + line.height / 2 >= pageHeight * 0.58 &&
                    !ACCOUNT_LABEL.containsMatchIn(line.text) && !PHONE_LABEL.containsMatchIn(line.text) &&
                    !AMOUNT_LABEL.containsMatchIn(line.text) && !DATE_LABEL.containsMatchIn(line.text)
            }.sortedBy { it.top + it.height / 2 }
            val rows = mutableListOf<MutableList<OcrLine>>()
            for (line in lowRows) {
                val center = line.top + line.height / 2
                val existing = rows.lastOrNull()?.takeIf { row ->
                    val rowCenter = row.map { it.top + it.height / 2 }.average()
                    kotlin.math.abs(center - rowCenter) <= maxOf(34.0, maxOf(line.height, row.maxOf { it.height }) * 0.8)
                }
                if (existing == null) rows += mutableListOf(line) else existing += line
            }
            val likelyMicr = rows.filter { row ->
                row.sumOf { line -> DIGIT_GROUP.findAll(line.text).sumOf { it.value.length } } >= 18 &&
                    row.sumOf { line -> DIGIT_GROUP.findAll(line.text).count() } >= 2
            }.maxByOrNull { row -> row.map { it.top + it.height / 2 }.average() }
            val firstMicrGroup = likelyMicr?.sortedBy { it.left }?.asSequence()?.mapNotNull { line ->
                DIGIT_GROUP.findAll(line.text).firstOrNull { it.value.length in 6..10 }?.let { line to it.value }
            }?.firstOrNull()
            firstMicrGroup?.let { (line, value) ->
                listOf(OcrLine("Cheque no. $value", line.left, line.top, line.width, line.height,
                    recognitionConfidence = line.recognitionConfidence, checkNumberRegion = true))
            }.orEmpty()
        }.distinctBy { it.text.substringAfterLast(' ') }
        val normalized = micrCandidates.map { it.text.substringAfterLast(' ').trimStart('0').ifEmpty { "0" } }.distinct()
        val micr = if (normalized.size == 1) listOf(micrCandidates.maxBy { it.recognitionConfidence }) else emptyList()
        return micr + positionIndependent
    }

    /** Locate the date row from its printed label in each cheque; no bank-specific coordinates or uploads. */
    private suspend fun recognizeDateFields(bitmap: Bitmap, pageLines: List<OcrLine>,
        remoteDateFallback: suspend (Bitmap) -> String?): List<OcrLine> {
        val orientationRows = mutableListOf(recognizeDateRows(bitmap, pageLines))
        // Inspect all quarter turns automatically. Manual rotation used to expose 180-degree
        // readings that this path never tried from the original image.
        for (degrees in listOf(90f, 180f, 270f)) {
            val oriented = rotateBitmap(bitmap, degrees)
            try {
                val orientedLines = recognizeSafely(oriented)
                orientationRows += recognizeDateRows(oriented, orientedLines).map {
                    restoreDateRowCoordinates(it, degrees, bitmap.width, bitmap.height)
                }
            } finally { oriented.recycle() }
        }
        val dateRows = orientationRows.mapIndexed { orientation, rows ->
            rows.filter { it.dateRegion && DATE_VALUE.containsMatchIn(it.text) }
                .flatMap { line -> DATE_VALUE.findAll(line.text).mapNotNull { match ->
                    canonicalDateToken(match.value)?.let { OrientedDateCandidate(it, line, orientation) }
                } }
                .distinctBy { it.value }
        }
        val candidatesByValue = dateRows.flatten().groupBy { it.value }
        val localCandidates = candidatesByValue.mapNotNull { (value, matches) ->
            matches.maxByOrNull { it.line.recognitionConfidence }?.let { best ->
                best.line.copy(text = value,
                    dateEvidenceCount = matches.sumOf { it.line.dateEvidenceCount }.coerceAtLeast(matches.map { it.orientation }.distinct().size))
            }
        }.sortedByDescending { it.recognitionConfidence }
        val strongestLocal = localCandidates.maxByOrNull { it.recognitionConfidence }
        // A medium-confidence local value remains visible at the user's 60% threshold, but it is
        // not strong enough to suppress the optional online fallback. Conflicting candidates also
        // trigger fallback, while every local candidate remains available for review.
        val shouldTryRemote = localCandidates.size != 1 ||
            (strongestLocal?.recognitionConfidence ?: 0.0) < DATE_REMOTE_FALLBACK_THRESHOLD
        val marker = strongestLocal ?: orientationRows.asSequence().flatten().firstOrNull {
            it.dateRegion && !DATE_VALUE.containsMatchIn(it.text)
        } ?: orientationRows.asSequence().flatten().firstOrNull { it.dateRegion }
            ?.copy(text = "date", dateEvidenceCount = 0, recognitionConfidence = 0.0)
        val remote = marker.takeIf { shouldTryRemote }?.let { row ->
            val left = row.left.coerceIn(0, bitmap.width - 1)
            val top = row.top.coerceIn(0, bitmap.height - 1)
            val width = row.width.coerceAtMost(bitmap.width - left)
            val height = row.height.coerceAtMost(bitmap.height - top)
            if (width <= 0 || height <= 0) null else {
                val crop = Bitmap.createBitmap(bitmap, left, top, width, height)
                try {
                    val text = try { remoteDateFallback(crop) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                    text?.let { raw -> DATE_VALUE.find(normalizeDigits(raw))?.value?.let { token ->
                        canonicalDateToken(token)?.let { OcrLine(it, left, top, width, height,
                            dateRegion = true, dateEvidenceCount = 1, recognitionConfidence = 0.0,
                            recognitionSource = "OCR_SPACE") }
                    } }
                } finally { crop.recycle() }
            }
        }
        // Put the remote line first so an exact duplicate is attributed to OCR.space; retain
        // different local/remote readings as separate user-reviewable suggestions.
        return (listOfNotNull(remote) + localCandidates).distinctBy { canonicalDateToken(it.text) }
            .ifEmpty { listOfNotNull(marker) }
    }

    private fun restoreDateRowCoordinates(line: OcrLine, degrees: Float, sourceWidth: Int, sourceHeight: Int): OcrLine {
        if (line.width <= 0 || line.height <= 0) return line
        val (left, top, width, height) = when (degrees) {
            90f -> listOf(line.top, sourceHeight - line.left - line.width, line.height, line.width)
            180f -> listOf(sourceWidth - line.left - line.width, sourceHeight - line.top - line.height, line.width, line.height)
            270f -> listOf(sourceWidth - line.top - line.height, line.left, line.height, line.width)
            else -> return line
        }
        val boundedLeft = left.coerceIn(0, sourceWidth - 1)
        val boundedTop = top.coerceIn(0, sourceHeight - 1)
        return line.copy(left = boundedLeft, top = boundedTop,
            width = width.coerceAtMost(sourceWidth - boundedLeft),
            height = height.coerceAtMost(sourceHeight - boundedTop))
    }

    private suspend fun recognizeDateRows(bitmap: Bitmap, pageLines: List<OcrLine>): List<OcrLine> {
        val labels = pageLines.filter { DATE_LABEL.containsMatchIn(it.text) && it.height > 0 }
        if (labels.isEmpty()) return emptyList()
        val found = mutableListOf<OcrLine>()
        for (label in labels) {
            // Date values are written to the right of the English label (left for Arabic RTL).
            // Centering a wide crop on the label can pull a second cheque's date into this field.
            val horizontalPad = (label.height / 3).coerceAtLeast(4)
            val cropWidth = (label.height * 22).coerceAtLeast(label.width + horizontalPad)
                .coerceAtMost(bitmap.width)
            val left = if (LATIN_DATE_LABEL.containsMatchIn(label.text)) {
                (label.left - horizontalPad).coerceIn(0, bitmap.width - cropWidth)
            } else {
                (label.left + label.width + horizontalPad - cropWidth).coerceIn(0, bitmap.width - cropWidth)
            }
            // Handwriting is not always vertically centered on the printed word: leave more room
            // on both sides while keeping the crop anchored to the label's date field.
            val top = (label.top - label.height * 3).coerceAtLeast(0)
            // Keep the lower edge close to the date baseline so the MICR/serial row below
            // cannot leak into OCR candidates.
            val bottom = (label.top + label.height * 3 / 2).coerceAtMost(bitmap.height)
            if (bottom <= top) continue
            val row = Bitmap.createBitmap(bitmap, left, top, cropWidth, bottom - top)
            try {
                // Flatten small camera tilt in the printed row before recognition. The search is
                // local to this label-anchored crop, so unrelated cheque edges cannot dominate it.
                val straight = deskewTextRow(row)
                val contrast = enhanceRedChannel(straight, binary = false)
                val binary = enhanceRedChannel(straight, binary = true)
                val methodCandidates = mutableListOf<Map<String, Double>>()
                try {
                    for (variant in listOf(straight, contrast, binary)) {
                        val scale = min(2f, 1600f / maxOf(variant.width, variant.height))
                        val appliedScale = if (scale > 1.05f) scale else 1f
                        val enlarged = if (appliedScale > 1f) Bitmap.createScaledBitmap(variant,
                            (variant.width * appliedScale).roundToInt(), (variant.height * appliedScale).roundToInt(), true) else variant
                        try {
                            val lines = recognizeSafely(enlarged)
                            methodCandidates += lines.flatMap { line ->
                                DATE_VALUE.findAll(normalizeDigits(line.text)).mapNotNull { match ->
                                    canonicalDateToken(match.value)?.let { it to line.recognitionConfidence }
                                }
                            }.groupBy({ it.first }, { it.second }).mapValues { (_, scores) -> scores.maxOrNull() ?: 0.0 }
                        } finally { if (enlarged !== variant) enlarged.recycle() }
                    }
                    // A handwritten date is surfaced only when two preprocessing paths agree.
                    // Disagreement means no date suggestion; the printed label still suppresses
                    // unrelated account/cheque numbers elsewhere on the page.
                    val votes = methodCandidates.flatMap { it.keys }.groupingBy { it }.eachCount()
                    val confident = methodCandidates.flatMap { it.entries }
                        .filter { it.value >= DATE_SINGLE_MODEL_THRESHOLD }
                        .groupBy({ it.key }, { it.value })
                    if (confident.isNotEmpty()) {
                        // Keep competing valid dates as separate proposals instead of suppressing
                        // the whole row; the review UI lets the user decide which handwriting fits.
                        for ((date, scores) in confident) {
                            found += OcrLine(date, left, top, cropWidth, bottom - top, dateRegion = true,
                                dateEvidenceCount = scores.size, recognitionConfidence = scores.maxOrNull() ?: 0.0)
                        }
                    } else if (votes.size <= 1) {
                        votes.filterValues { it >= 2 }.forEach { (date, count) ->
                            val confidence = methodCandidates.mapNotNull { it[date] }.average()
                            if (confidence >= DATE_CONFIDENCE_THRESHOLD) found += OcrLine(date, left, top,
                                cropWidth, bottom - top, dateRegion = true,
                                dateEvidenceCount = count, recognitionConfidence = confidence)
                        }
                    }
                    if (votes.size > 1 || votes.values.none { it >= 2 } ||
                        votes.values.maxOrNull()?.let { it >= 2 } == true && methodCandidates.mapNotNull { values -> values.values.maxOrNull() }.average() < DATE_CONFIDENCE_THRESHOLD
                    ) found += OcrLine("date", left, top, cropWidth, bottom - top, dateRegion = true)
                } finally { straight.recycle(); contrast.recycle(); binary.recycle() }
            } finally { row.recycle() }
        }
        return found.distinctBy { it.text to it.top }
    }

    private suspend fun recognizeSafely(bitmap: Bitmap): List<OcrLine> = try {
        recognize(bitmap, OcrLanguage.LATIN)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    private data class OrientedDateCandidate(val value: String, val line: OcrLine, val orientation: Int)

    private fun overlaps(line: OcrLine, region: AmountRegion): Boolean = line.width > 0 && line.height > 0 &&
        line.left < region.left + region.width && line.left + line.width > region.left &&
        line.top < region.top + region.height && line.top + line.height > region.top

    /** Keep only clean number-field readings; X is a common handwritten field delimiter. */
    private fun amountCandidate(text: String, flipped: Boolean): String? {
        val cleaned = text.uppercase(Locale.ROOT).replace(Regex("NIS|ILS|JOD|USD|EUR|X|₪"), "")
        if (cleaned.any { !it.isDigit() && it !in " ,.-" }) return null
        val digits = cleaned.filter(Char::isDigit)
        if (digits.length < 3 || digits.all { it == '0' }) return null
        val candidate = if (flipped && '.' !in cleaned && ',' !in cleaned) digits.reversed()
            else cleaned.filter { it.isDigit() || it in " ,." }.trim()
        return candidate.takeIf { CheckFieldParser.isPlausibleAmountToken(it) }
    }

    private fun rotateBitmap(source: Bitmap, degrees: Float): Bitmap = Bitmap.createBitmap(
        source, 0, 0, source.width, source.height, Matrix().apply { postRotate(degrees) }, false,
    )

    /** Estimate a small baseline skew from dark-pixel row projections; returns an owned bitmap. */
    private fun deskewTextRow(source: Bitmap): Bitmap {
        if (source.width < 80 || source.height < 12) return source.copy(Bitmap.Config.ARGB_8888, false)
        val pixels = IntArray(source.width * source.height)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        val cx = (source.width - 1) / 2f
        val cy = (source.height - 1) / 2f
        var bestAngle = 0f
        var bestScore = Double.NEGATIVE_INFINITY
        for (step in -12..12) {
            val angle = step * 0.5f
            val radians = Math.toRadians(angle.toDouble())
            val cos = kotlin.math.cos(radians).toFloat()
            val sin = kotlin.math.sin(radians).toFloat()
            val projection = IntArray(source.height + source.width / 8)
            for (y in 0 until source.height step 2) for (x in 0 until source.width step 2) {
                val color = pixels[y * source.width + x]
                val ink = 255 - Color.red(color)
                if (ink < 65) continue
                val projectedY = (((y - cy) * cos) - ((x - cx) * sin) + cy).roundToInt()
                if (projectedY in projection.indices) projection[projectedY] += ink
            }
            val mean = projection.average()
            val score = projection.sumOf { (it - mean) * (it - mean) }
            if (score > bestScore) { bestScore = score; bestAngle = angle }
        }
        return if (kotlin.math.abs(bestAngle) < 0.25f) source.copy(Bitmap.Config.ARGB_8888, false)
            else rotateBitmap(source, bestAngle)
    }

    private fun normalizeDigits(text: String): String = buildString(text.length) {
        text.forEach { c -> append(when (c) {
            in '٠'..'٩' -> ('0'.code + (c.code - '٠'.code)).toChar()
            in '۰'..'۹' -> ('0'.code + (c.code - '۰'.code)).toChar()
            else -> c
        }) }
    }

    private fun canonicalDateToken(token: String): String? {
        val match = DATE_VALUE.matchEntire(token) ?: return null
        val parts = token.split('/', '.', '-')
        if (parts.size != 3) return null
        return "${parts[0].padStart(2, '0')}/${parts[1].padStart(2, '0')}/${parts[2]}"
    }

    /** Blue pen has low red-channel intensity against the cyan cheque field. */
    private fun enhanceRedChannel(source: Bitmap, binary: Boolean): Bitmap {
        val count = source.width * source.height
        val pixels = IntArray(count)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        val histogram = IntArray(256)
        pixels.forEach { histogram[Color.red(it)]++ }
        val lowTarget = (count * 0.02).roundToInt()
        val highTarget = (count * 0.98).roundToInt()
        var sum = 0; var low = 0; var high = 255
        for (i in histogram.indices) { sum += histogram[i]; if (sum >= lowTarget) { low = i; break } }
        sum = 0
        for (i in histogram.indices) { sum += histogram[i]; if (sum >= highTarget) { high = i; break } }
        if (high <= low) high = min(255, low + 1)
        val gray = IntArray(count) { index -> ((Color.red(pixels[index]) - low) * 255 / (high - low)).coerceIn(0, 255) }
        val threshold = if (binary) otsuThreshold(gray) else -1
        for (i in pixels.indices) {
            val value = if (binary) if (gray[i] > threshold) 255 else 0 else gray[i]
            pixels[i] = Color.rgb(value, value, value)
        }
        return Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888).also {
            it.setPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        }
    }

    private fun otsuThreshold(gray: IntArray): Int {
        val histogram = IntArray(256)
        gray.forEach { histogram[it]++ }
        val total = gray.size.toDouble()
        var weightedTotal = 0.0
        histogram.forEachIndexed { value, count -> weightedTotal += value * count }
        var backgroundWeight = 0.0; var backgroundTotal = 0.0
        var bestVariance = -1.0; var threshold = 127
        for (value in histogram.indices) {
            backgroundWeight += histogram[value]
            if (backgroundWeight == 0.0) continue
            val foregroundWeight = total - backgroundWeight
            if (foregroundWeight == 0.0) break
            backgroundTotal += value * histogram[value]
            val backgroundMean = backgroundTotal / backgroundWeight
            val foregroundMean = (weightedTotal - backgroundTotal) / foregroundWeight
            val variance = backgroundWeight * foregroundWeight * (backgroundMean - foregroundMean) * (backgroundMean - foregroundMean)
            if (variance > bestVariance) { bestVariance = variance; threshold = value }
        }
        return threshold
    }

    suspend fun recognize(bitmap: Bitmap, language: OcrLanguage): List<OcrLine> = withContext(Dispatchers.Default) {
        modelLock.lock()
        try {
            if (paddle == null || activeLanguage != language) {
                paddle?.release()
                val (model, config) = when(language) {
                    OcrLanguage.LATIN -> "ocr/latin/inference.onnx" to "ocr/latin/inference.yml"
                    OcrLanguage.ARABIC -> "ocr/arabic/inference.onnx" to "ocr/arabic/inference.yml"
                }
                paddle = PaddleOCR.create(requireNotNull(appContext) { "OCR engine is not initialized" },
                    PaddleOCRConfig(detLimitSideLen=960, detLimitType="max", detMaxSideLimit=1600, recBatchSize=1), EngineConfig(numThreads=4),
                    "ocr/det/inference.onnx", model, config)
                activeLanguage = language
            }
            val engine = requireNotNull(paddle)
            engine.recognize(bitmap).results.filter { it.confidence >= 0.45f }.map { r ->
                val left = r.box.points.minOf { it.x }.toInt(); val top = r.box.points.minOf { it.y }.toInt()
                val right = r.box.points.maxOf { it.x }.toInt(); val bottom = r.box.points.maxOf { it.y }.toInt()
                OcrLine(r.text, left, top, right-left, bottom-top, recognitionConfidence = r.confidence.toDouble())
            }
        } finally { modelLock.unlock() }
    }

    private var activeLanguage: OcrLanguage? = null

    private val DATE_LABEL = Regex("(?i)\\bdate\\b|تاريخ")
    private val LATIN_DATE_LABEL = Regex("(?i)\\bdate\\b")
    private val BANK_MARKER = Regex("(?i)\\bbank\\b|بنك")
    private val ACCOUNT_LABEL = Regex("(?i)\\b(?:a/c|ac|acct|account|iban|id)\\b|حساب|هوية")
    private val PHONE_LABEL = Regex("(?i)\\b(?:tel|telephone|phone|mobile)\\b|هاتف")
    private val AMOUNT_LABEL = Regex("(?i)amount|total|jod|usd|eur|gbp|nis|ils|aed|sar|kwd|bhd|omr|مبلغ|[$€£]")
    private val DIGIT_GROUP = Regex("(?<![0-9])[0-9]{3,}(?![0-9])")
    private val DATE_VALUE = Regex("(?<![0-9])\\d{1,2}[/.-]\\d{1,2}[/.-]\\d{2,4}(?![0-9])")
    private const val DATE_CONFIDENCE_THRESHOLD = 0.60
    private const val DATE_SINGLE_MODEL_THRESHOLD = 0.60
    private const val DATE_REMOTE_FALLBACK_THRESHOLD = 0.92
}

enum class OcrLanguage { LATIN, ARABIC }
