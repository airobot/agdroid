package dev.agdroid.core

/**
 * Панели над страницей при прокрутке, как у браузера на телефоне: прокрутили вниз дальше [slop] — прячутся, вверх
 * дальше [slop] — возвращаются, у верха страницы видны всегда. Иначе панели не вернуть, не дойдя до верха.
 */
class ScrollBars(private val slop: Int) {
    var hidden = false
        private set
    private var run = 0

    /** Новое положение [y] после сдвига на [dy] (вниз — больше нуля); ответ — спрятаны ли панели теперь. */
    fun scrolled(y: Int, dy: Int): Boolean {
        if (y <= 0) { run = 0; hidden = false; return hidden }
        if (dy == 0) return hidden
        // путь в одну сторону; поворот начинает его заново
        run = if (run == 0 || (run > 0) == (dy > 0)) run + dy else dy
        if (run > slop) hidden = true
        if (run < -slop) hidden = false
        return hidden
    }

    /** Нажатие по картинке: прокручивать нечего, панели прячет и возвращает касание. */
    fun toggle(): Boolean { run = 0; hidden = !hidden; return hidden }

    fun show() { run = 0; hidden = false }
}
