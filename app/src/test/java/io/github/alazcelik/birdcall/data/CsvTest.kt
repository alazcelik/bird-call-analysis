package io.github.alazcelik.birdcall.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.StringReader

class CsvTest {
    private fun parse(s: String) = Csv.read(StringReader(s))

    @Test
    fun plainRows() {
        assertEquals(listOf(listOf("a", "b", "c"), listOf("1", "2", "3")), parse("a,b,c\n1,2,3\n"))
    }

    @Test
    fun lastRowWithoutTrailingNewline() {
        assertEquals(listOf(listOf("a", "b"), listOf("1", "2")), parse("a,b\n1,2"))
    }

    @Test
    fun crlfLineEndings() {
        assertEquals(listOf(listOf("a", "b"), listOf("1", "2")), parse("a,b\r\n1,2\r\n"))
    }

    @Test
    fun emptyFields() {
        assertEquals(listOf(listOf("a", "", "c"), listOf("", "", "")), parse("a,,c\n,,\n"))
    }

    @Test
    fun quotedFieldWithComma() {
        assertEquals(listOf(listOf("x", "Robin, European", "y")), parse("x,\"Robin, European\",y\n"))
    }

    @Test
    fun escapedQuotes() {
        assertEquals(listOf(listOf("say \"hi\"", "z")), parse("\"say \"\"hi\"\"\",z\n"))
    }

    @Test
    fun newlineInsideQuotes() {
        assertEquals(listOf(listOf("line1\nline2", "b"), listOf("c", "d")), parse("\"line1\nline2\",b\nc,d\n"))
    }

    @Test
    fun byteOrderMarkIsSkipped() {
        val rows = parse("﻿ix,name\n0,Gun\n")
        assertEquals("ix", rows[0][0])
        assertEquals(listOf("0", "Gun"), rows[1])
    }

    @Test
    fun utf8NamesSurvive() {
        assertEquals(listOf(listOf("İspinoz", "Kızıl şahin")), parse("İspinoz,Kızıl şahin\n"))
    }

    @Test
    fun escapeOnlyQuotesWhenNeeded() {
        assertEquals("plain", Csv.escape("plain"))
        assertEquals("", Csv.escape(null))
        assertEquals("42", Csv.escape(42))
        assertEquals("\"a,b\"", Csv.escape("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", Csv.escape("say \"hi\""))
        assertEquals("\"two\nlines\"", Csv.escape("two\nlines"))
        assertEquals("\"cr\rhere\"", Csv.escape("cr\rhere"))
    }

    @Test
    fun lineRoundTripsThroughRead() {
        val values = listOf("Fringilla coelebs", "Chaffinch, Common", "he said \"tweet\"", "multi\nline", "", "İbis")
        val text = Csv.line(values) + "\n" + Csv.line(listOf("a", "b")) + "\n"
        assertEquals(listOf(values, listOf("a", "b")), parse(text))
    }

    @Test
    fun lineWithNullsAndNumbers() {
        assertEquals("1,,true,0.5", Csv.line(listOf(1, null, true, 0.5)))
    }
}
