package org.punkrecordz.totem.io.compression

object CompressionType {

    val NONE: Compression = NoneCompression

    val GZIP: Compression = GzipCompression()

    val ZLIB: Compression = ZlibCompression()

    fun gzip(level: Int = 1): Compression = GzipCompression(level)

    fun zlib(level: Int = 1): Compression = ZlibCompression(level)

}
