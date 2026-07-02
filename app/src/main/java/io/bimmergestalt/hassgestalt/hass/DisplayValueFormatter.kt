package io.bimmergestalt.hassgestalt.hass

import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

object DisplayValueFormatter {
	private val numericPattern = Regex("[-+]?\\d+(?:[\\.,]\\d+)?")

	fun formatNumericText(value: String, locale: Locale = Locale.getDefault()): String {
		val trimmed = value.trim()
		if (!numericPattern.matches(trimmed)) {
			return value
		}

		val numericValue = trimmed.replace(',', '.').toDoubleOrNull() ?: return value
		val formatter = DecimalFormat("0.00", DecimalFormatSymbols.getInstance(locale)).apply {
			roundingMode = RoundingMode.HALF_UP
		}
		return formatter.format(numericValue)
	}

	fun formatStateText(value: String, unit: String? = null, locale: Locale = Locale.getDefault()): String {
		val formattedValue = formatNumericText(value, locale)
		return if (unit.isNullOrBlank()) formattedValue else "$formattedValue $unit"
	}
}