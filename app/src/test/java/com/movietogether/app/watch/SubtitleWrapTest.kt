package com.movietogether.app.watch

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class SubtitleWrapTest {
    @Test fun nativeBoundaryAndExplicitTie() {
        if (!System.getProperty("speech.native", "true").toBoolean()) return
        assertEquals(1,SubtitleWrap.nativeCut("a b"))
        assertEquals(1,SubtitleWrap.nativeCut("a a a"))
        assertEquals(-1,SubtitleWrap.nativeCut("\u00a0\t"))
        assertEquals(2,SubtitleWrap.nativeCut("😃 x"))
        val method = SubtitleWrap::class.java.getDeclaredMethod("cutNative",String::class.java)
        method.isAccessible=true
        fun call(text:String?)=method.invoke(null,text) as Int
        assertEquals(-2,call(null))
        assertEquals(-2,call("x".repeat(16385)))
        assertEquals(-1,call(""))
    }

    @Test fun actualWrapParityWithUnicodeCapitalizationAndMalformedText() {
        val words=listOf("a","ß","ı","é","😃","\ud800"," ","\u00a0","", "x".repeat(60))
        val random=Random(217)
        repeat(5000) {
            val text=buildString { repeat(random.nextInt(0,40)) { append(words.random(random));append(if(random.nextBoolean()) " " else "") } }
            assertEquals(SubtitleWrap.wrap(text,false),SubtitleWrap.wrap(text))
        }
        val long="a".repeat(20_000)+" "+"b".repeat(20_000)
        assertNull(SubtitleWrap.nativeCut(long))
        assertEquals(SubtitleWrap.wrap(long,false),SubtitleWrap.wrap(long))
    }
}
