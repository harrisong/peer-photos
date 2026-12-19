package app.peerphotos

import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

private val accents = Regex("\\p{M}+")
private val whitespace = Regex("\\s+")
internal fun searchText(text: String) = accents.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase(Locale.getDefault())
internal fun searchTerms(query: String) = searchText(query).trim().split(whitespace).filter { it.isNotEmpty() }
internal fun searchDay(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate().toString()
