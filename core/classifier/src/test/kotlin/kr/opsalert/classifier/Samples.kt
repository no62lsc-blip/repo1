package kr.opsalert.classifier

import java.io.File

/** samples/messages.txt: 한 줄에 "발신번호<TAB>본문", 본문의 줄바꿈은 \n 으로 적는다. */
object Samples {
    data class Line(val index: Long, val sender: String, val body: String)

    fun load(): List<Line> {
        val dir = File(System.getProperty("samples.dir") ?: "samples")
        return File(dir, "messages.txt").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .mapIndexed { i, line ->
                val (sender, body) = line.split('\t', limit = 2)
                Line(i.toLong(), sender, body.replace("\\n", "\n"))
            }
    }
}
