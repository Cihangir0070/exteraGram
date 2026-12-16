/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.extras

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.cdsoftware.ultimate.net.NetGuard
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.ImageLocation
import org.telegram.messenger.MessageObject
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.tgnet.ConnectionsManager
import org.telegram.tgnet.TLObject
import org.telegram.tgnet.TLRPC
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * "Kanaldan kitap": turns a chat (oldest post first) into a book.
 *
 *  - PDF: title page, table of contents with page numbers, one section per post
 *    (its first line is the heading), photos, page numbers; a heading never stays
 *    alone at the bottom of a page.
 *  - EPUB: the same content with a clickable table of contents (opens in any
 *    e-book reader, also BOOKMIND).
 *
 * Runs on a background thread; progress goes to [Progress].
 */
class BookExport(
    private val account: Int,
    private val dialogId: Long,
    private val title: String,
    private val withPhotos: Boolean,
    private val maxPosts: Int,      // 0 = all
    private val makePdf: Boolean,
    private val makeEpub: Boolean,
    private val progress: Progress,
) {
    interface Progress {
        fun update(text: String)
        fun done(files: List<File>, error: String?)
    }

    private class Section(val heading: String, val body: String, val date: Int, val photo: File?, val id: Int)

    @Volatile var cancelled = false

    // must live outside the app's private data dir, otherwise saving to Downloads is refused
    private val workDir = File(
        org.telegram.messenger.ApplicationLoader.applicationContext.getExternalFilesDir(null) ?: AndroidUtilities.getCacheDir(),
        "montegram_book"
    ).apply { mkdirs() }
    private val dateFmt = SimpleDateFormat("d MMMM yyyy", Locale("tr"))

    fun start() {
        Thread({
            try {
                val sections = collect()
                if (cancelled) return@Thread progress.done(emptyList(), "İptal edildi")
                if (sections.isEmpty()) return@Thread progress.done(emptyList(), "Bu sohbette kitaba konacak yazı ya da fotoğraf bulunamadı.")
                val out = ArrayList<File>()
                val safe = title.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(60).ifBlank { "Montegram kitap" }
                if (makePdf) {
                    progress.update("PDF hazırlanıyor…")
                    out += writePdf(sections, File(workDir, "$safe.pdf"))
                }
                if (makeEpub) {
                    progress.update("EPUB hazırlanıyor…")
                    out += writeEpub(sections, File(workDir, "$safe.epub"))
                }
                progress.done(out, null)
            } catch (e: Throwable) {
                FileLog.e(e)
                progress.done(emptyList(), e.message ?: "Bilinmeyen hata")
            }
        }, "MontegramBook").start()
    }

    /* ---------------- 1. read the chat ---------------- */

    private fun collect(): List<Section> {
        val mc = MessagesController.getInstance(account)
        val peer = mc.getInputPeer(dialogId)
        val all = ArrayList<TLRPC.Message>()
        var offsetId = 0
        while (!cancelled) {
            val req = TLRPC.TL_messages_getHistory().apply {
                this.peer = peer
                offset_id = offsetId
                limit = 100
            }
            val res = call(req) as? TLRPC.messages_Messages ?: break
            mc.putUsers(res.users, false)
            mc.putChats(res.chats, false)
            if (res.messages.isEmpty()) break
            all += res.messages
            offsetId = res.messages.last().id
            progress.update("Mesajlar okunuyor… ${all.size}")
            if (maxPosts in 1..all.size) break
            Thread.sleep(300)
        }
        all.sortBy { it.id }
        val posts = all.filter { it !is TLRPC.TL_messageService }.let { if (maxPosts > 0) it.takeLast(maxPosts) else it }

        val sections = ArrayList<Section>()
        posts.forEachIndexed { i, m ->
            if (cancelled) return sections
            val text = m.message.orEmpty().trim()
            val isPhoto = m.media is TLRPC.TL_messageMediaPhoto
            if (text.isEmpty() && !(isPhoto && withPhotos)) return@forEachIndexed
            var photo: File? = null
            if (isPhoto && withPhotos) {
                progress.update("Fotoğraflar indiriliyor… ${i + 1}/${posts.size}")
                photo = downloadPhoto(m)
            }
            val firstLine = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            val heading = when {
                firstLine.isEmpty() -> "Fotoğraf"
                firstLine.length <= 90 -> firstLine
                else -> firstLine.take(87).trimEnd() + "…"
            }
            val body = if (firstLine.isNotEmpty() && firstLine.length <= 90) text.removePrefix(firstLine).trim() else text
            sections += Section(heading, body, m.date, photo, m.id)
        }
        return sections
    }

    private fun downloadPhoto(m: TLRPC.Message): File? {
        val photo = m.media?.photo ?: return null
        val size = FileLoader.getClosestPhotoSizeWithSize(photo.sizes, 1280) ?: return null
        val loader = FileLoader.getInstance(account)
        val target = loader.getPathToAttach(size, true)
        if (target.exists() && target.length() > 0) return target
        if (!NetGuard.waitUntilAllowed({ !cancelled }, { n -> if (n != null) progress.update(n) })) return null
        val name = FileLoader.getAttachFileName(size)
        val latch = CountDownLatch(1)
        val result = AtomicReference<File?>()
        val obs = object : NotificationCenter.NotificationCenterDelegate {
            override fun didReceivedNotification(id: Int, acc: Int, vararg args: Any?) {
                if (args.isEmpty() || name != args[0]) return
                if (id == NotificationCenter.fileLoaded) result.set(args.getOrNull(1) as? File)
                latch.countDown()
            }
        }
        val parent = MessageObject(account, m, false, false)
        AndroidUtilities.runOnUIThread {
            val nc = NotificationCenter.getInstance(account)
            nc.addObserver(obs, NotificationCenter.fileLoaded)
            nc.addObserver(obs, NotificationCenter.fileLoadFailed)
            loader.loadFile(ImageLocation.getForPhoto(size, photo), parent, "jpg", FileLoader.PRIORITY_NORMAL, 1)
        }
        try {
            latch.await(2, TimeUnit.MINUTES)
        } finally {
            AndroidUtilities.runOnUIThread {
                val nc = NotificationCenter.getInstance(account)
                nc.removeObserver(obs, NotificationCenter.fileLoaded)
                nc.removeObserver(obs, NotificationCenter.fileLoadFailed)
            }
        }
        val f = result.get() ?: target
        if (f.exists()) NetGuard.account(f.length())
        return if (f.exists() && f.length() > 0) f else null
    }

    private fun call(req: TLObject): TLObject? {
        val latch = CountDownLatch(1)
        val out = AtomicReference<TLObject?>()
        ConnectionsManager.getInstance(account).sendRequest(req) { res, _ ->
            out.set(res); latch.countDown()
        }
        latch.await(60, TimeUnit.SECONDS)
        return out.get()
    }

    /* ---------------- 2. PDF ---------------- */

    private val pageW = 420  // A5 in points
    private val pageH = 595
    private val margin = 42f
    private val contentW get() = (pageW - 2 * margin).toInt()

    private val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11.5f; color = Color.BLACK }
    private val headPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14f; color = Color.BLACK; typeface = Typeface.DEFAULT_BOLD }
    private val datePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 8.5f; color = Color.GRAY }
    private val footPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9f; color = Color.DKGRAY; textAlign = Paint.Align.CENTER }

    private fun layout(text: CharSequence, paint: TextPaint): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, contentW)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.15f)
            .setIncludePad(false)
            .build()

    /** Lays the content out once to know on which page each section starts. */
    private fun paginate(sections: List<Section>, firstPage: Int, draw: PdfDraw?): IntArray {
        val starts = IntArray(sections.size)
        var page = firstPage
        var y = margin
        fun newPage() {
            draw?.finishPage(page)
            page++
            draw?.startPage(page)
            y = margin
        }
        draw?.startPage(page)
        val bottom = pageH - margin - 14
        sections.forEachIndexed { i, s ->
            val head = layout(s.heading, headPaint)
            val date = if (s.date > 0) layout(dateFmt.format(Date(s.date * 1000L)), datePaint) else null
            val body = if (s.body.isNotEmpty()) layout(s.body, bodyPaint) else null
            val firstBodyLines = if (body != null) body.getLineBottom(minOf(2, body.lineCount - 1)).toFloat() else 0f
            // keep the heading with at least three lines (or the photo) of its content
            val need = head.height + (date?.height ?: 0) + 8 + if (body != null) firstBodyLines else 60f
            if (y > margin && y + need > bottom) newPage()
            starts[i] = page
            draw?.drawLayout(head, y); y += head.height + 2
            if (date != null) { draw?.drawLayout(date, y); y += date.height + 6 }
            if (s.photo != null) {
                val size = photoSize(s.photo)
                if (size != null) {
                    if (y + size.second > bottom) newPage()
                    draw?.drawPhoto(s.photo, y, size.first, size.second)
                    y += size.second + 8
                }
            }
            if (body != null) {
                var line = 0
                while (line < body.lineCount) {
                    var last = line
                    while (last < body.lineCount && y + (body.getLineBottom(last) - body.getLineTop(line)) <= bottom) last++
                    if (last == line) { newPage(); continue }
                    draw?.drawLines(body, line, last, y)
                    y += body.getLineBottom(last - 1) - body.getLineTop(line)
                    line = last
                    if (line < body.lineCount) newPage()
                }
            }
            y += 18
        }
        draw?.finishPage(page)
        return starts
    }

    private fun photoSize(f: File): Pair<Float, Float>? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        val w = contentW.toFloat()
        var h = w * o.outHeight / o.outWidth
        val maxH = pageH - 2 * margin - 40
        if (h > maxH) h = maxH
        return (h * o.outWidth / o.outHeight) to h
    }

    private inner class PdfDraw(val doc: PdfDocument) {
        private var current: PdfDocument.Page? = null
        val canvas: Canvas get() = current!!.canvas

        fun startPage(n: Int) {
            current = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, n).create())
        }

        fun finishPage(n: Int) {
            val p = current ?: return
            p.canvas.drawText(n.toString(), pageW / 2f, pageH - margin / 2, footPaint)
            doc.finishPage(p)
            current = null
        }

        /** Finishes a page without a page number (title page). */
        fun finishPlain() {
            val p = current ?: return
            doc.finishPage(p)
            current = null
        }

        fun drawLayout(l: StaticLayout, y: Float) {
            canvas.save(); canvas.translate(margin, y); l.draw(canvas); canvas.restore()
        }

        fun drawLines(l: StaticLayout, from: Int, to: Int, y: Float) {
            val top = l.getLineTop(from).toFloat()
            val bottom = l.getLineBottom(to - 1).toFloat()
            canvas.save()
            canvas.translate(margin, y - top)
            canvas.clipRect(0f, top, contentW.toFloat(), bottom)
            l.draw(canvas)
            canvas.restore()
        }

        fun drawPhoto(f: File, y: Float, w: Float, h: Float) {
            val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
            val bmp: Bitmap = BitmapFactory.decodeFile(f.absolutePath, opts) ?: return
            val left = margin + (contentW - w) / 2
            canvas.drawBitmap(bmp, null, android.graphics.RectF(left, y, left + w, y + h), Paint(Paint.FILTER_BITMAP_FLAG))
            bmp.recycle()
        }
    }

    private fun writePdf(sections: List<Section>, file: File): File {
        val tocPerPage = 28
        val tocPages = (sections.size + tocPerPage - 1) / tocPerPage
        val firstContent = 2 + tocPages // 1 = title page
        val starts = paginate(sections, firstContent, null)

        val doc = PdfDocument()
        val d = PdfDraw(doc)
        // title page
        d.startPage(1)
        val t = layout(title, TextPaint(headPaint).apply { textSize = 22f })
        d.drawLayout(t, pageH / 3f)
        val sub = layout("${sections.size} bölüm · Montegram ile hazırlandı", datePaint)
        d.drawLayout(sub, pageH / 3f + t.height + 12)
        d.finishPlain()
        // table of contents
        val tocPaint = TextPaint(bodyPaint).apply { textSize = 10.5f }
        var idx = 0
        for (p in 0 until tocPages) {
            d.startPage(2 + p)
            var y = margin
            if (p == 0) {
                val h = layout("İçindekiler", headPaint); d.drawLayout(h, y); y += h.height + 12
            }
            while (idx < sections.size && y < pageH - margin - 20) {
                val label = "${idx + 1}. " + sections[idx].heading.let { if (it.length > 60) it.take(57) + "…" else it }
                d.canvas.drawText(label, margin, y + 10, tocPaint)
                val num = starts[idx].toString()
                d.canvas.drawText(num, pageW - margin - tocPaint.measureText(num), y + 10, tocPaint)
                y += 17
                idx++
            }
            d.finishPage(2 + p)
        }
        // content
        paginate(sections, firstContent, d)
        FileOutputStream(file).use { doc.writeTo(it) }
        doc.close()
        return file
    }

    /* ---------------- 3. EPUB ---------------- */

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun writeEpub(sections: List<Section>, file: File): File {
        val chapterSize = 40
        val chapters = sections.chunked(chapterSize)
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            // "mimetype" must be first and stored
            val mime = "application/epub+zip".toByteArray()
            val e = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED; size = mime.size.toLong(); compressedSize = mime.size.toLong()
                crc = CRC32().apply { update(mime) }.value
            }
            zip.putNextEntry(e); zip.write(mime); zip.closeEntry()
            fun put(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
            }
            put("META-INF/container.xml", """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            val images = ArrayList<String>()
            val manifest = StringBuilder()
            val spine = StringBuilder()
            val nav = StringBuilder()
            var n = 0
            chapters.forEachIndexed { ci, list ->
                val body = StringBuilder()
                list.forEach { s ->
                    n++
                    val anchor = "s$n"
                    nav.append("<li><a href=\"c$ci.xhtml#$anchor\">${esc(s.heading)}</a></li>")
                    body.append("<h2 id=\"$anchor\">${esc(s.heading)}</h2>")
                    if (s.date > 0) body.append("<p class=\"d\">${esc(dateFmt.format(Date(s.date * 1000L)))}</p>")
                    if (s.photo != null && s.photo.exists()) {
                        val img = "img$n.jpg"
                        zip.putNextEntry(ZipEntry("OEBPS/$img")); s.photo.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
                        images += img
                        body.append("<p><img src=\"$img\" alt=\"\"/></p>")
                    }
                    s.body.split(Regex("\\n\\s*\\n")).filter { it.isNotBlank() }.forEach {
                        body.append("<p dir=\"auto\">${esc(it.trim()).replace("\n", "<br/>")}</p>")
                    }
                }
                put("OEBPS/c$ci.xhtml", """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xml:lang="tr"><head><title>${esc(title)}</title><style>body{font-family:serif;line-height:1.5}h2{page-break-after:avoid;margin-top:1.4em}p.d{color:#777;font-size:.8em;margin-top:-.6em}img{max-width:100%}</style></head><body>$body</body></html>""")
                manifest.append("<item id=\"c$ci\" href=\"c$ci.xhtml\" media-type=\"application/xhtml+xml\"/>")
                spine.append("<itemref idref=\"c$ci\"/>")
            }
            images.forEach { manifest.append("<item id=\"${it.substringBefore('.')}\" href=\"$it\" media-type=\"image/jpeg\"/>") }
            put("OEBPS/nav.xhtml", """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>İçindekiler</title></head><body><nav epub:type="toc" id="toc"><h1>İçindekiler</h1><ol>$nav</ol></nav></body></html>""")
            val uid = "montegram-" + dialogId + "-" + System.currentTimeMillis()
            put("OEBPS/content.opf", """<?xml version="1.0" encoding="utf-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">$uid</dc:identifier><dc:title>${esc(title)}</dc:title><dc:language>tr</dc:language><meta property="dcterms:modified">${SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date())}</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>$manifest</manifest><spine><itemref idref="nav"/>$spine</spine></package>""")
        }
        return file
    }
}
