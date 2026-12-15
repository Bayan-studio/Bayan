package com.bayan.studio.data

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Selects an existing official CPAL palette on native platforms without a font-palette API. */
internal object QuranFontPalettes {
    fun usePalette(source:ByteArray,palette:Int):ByteArray {
        val bytes=source.copyOf();val b=ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        require(bytes.size>=12)
        val count=b.getShort(4).toInt() and 0xFFFF
        require(count in 1..256 && 12+count*16<=bytes.size)
        data class Table(val record:Int,val offset:Int,val length:Int)
        fun table(tag:String):Table {
            val record=(0 until count).map {12+it*16}.firstOrNull { record ->
                String(bytes,record,4,Charsets.US_ASCII)==tag
            } ?: error("ملف الخط لا يحتوي جدول $tag.")
            val offset=b.getInt(record+8);val length=b.getInt(record+12)
            require(offset>=0 && length>=0 && offset.toLong()+length<=bytes.size)
            return Table(record,offset,length)
        }
        val cpal=table("CPAL");require(cpal.length>=14)
        val palettes=b.getShort(cpal.offset+4).toInt() and 0xFFFF
        require(palette in 0 until palettes && cpal.length>=12+palettes*2)
        b.putShort(cpal.offset+12,b.getShort(cpal.offset+12+palette*2))
        fun checksum(offset:Int,length:Int):Long {
            var sum=0L;var i=0
            while(i<length) {
                var word=0L
                for(j in 0..3)word=(word shl 8) or if(i+j<length)(bytes[offset+i+j].toLong() and 255)else 0
                sum=(sum+word) and 0xFFFFFFFFL;i+=4
            }
            return sum
        }
        val head=table("head");require(head.length>=12)
        b.putInt(head.offset+8,0)
        b.putInt(cpal.record+4,checksum(cpal.offset,cpal.length).toInt())
        b.putInt(head.record+4,checksum(head.offset,head.length).toInt())
        b.putInt(head.offset+8,((0xB1B0AFBAL-checksum(0,bytes.size)) and 0xFFFFFFFFL).toInt())
        return bytes
    }
}
