package dev.frame.app

data class RewindOption(val mib: Int, val label: String)

object RewindLimits {
    const val defaultMiB = 512
    val choices = listOf(0, 128, 256, defaultMiB, 1024, 2048).map { size ->
        RewindOption(size, when {
            size == 0 -> "Выключен"
            size >= 1024 -> "${size / 1024} ГБ"
            else -> "$size МБ"
        })
    }

    fun option(mib: Int): RewindOption = choices.firstOrNull { it.mib == mib }
        ?: choices.first { it.mib == defaultMiB }

    fun hint(mib: Int): String {
        val size = option(mib).mib
        val minutes = (size * 1024L * 1024 * 8 + 300_000_000) / 600_000_000
        val note = if (size == 0) "При перемотке плеер может снова запросить видео из сети."
            else "При 10 Мбит/с поместится около $minutes мин видео, включая буфер впереди."
        return "$note Настройка действует со следующего видео. Сохранённые фильмы останутся на устройстве."
    }
}
