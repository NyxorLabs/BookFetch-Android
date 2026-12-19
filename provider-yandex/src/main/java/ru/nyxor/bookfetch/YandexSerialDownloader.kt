package ru.nyxor.bookfetch

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.*
import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.provider.YandexCatalogProvider

internal class YandexSerialDownloader(private val account: YandexIdAccount,
    private val storage: DownloadStorage,private val cache: SerialEpisodeCache,metadataHttp: OkHttpClient) {
    private val provider=YandexCatalogProvider(metadataHttp)
    private val client=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(10,TimeUnit.SECONDS)
        .readTimeout(20,TimeUnit.SECONDS).callTimeout(180,TimeUnit.SECONDS).build()
    private suspend fun <T> execute(call: Call,block: suspend(Response)->T): T=coroutineScope {
        val watcher=launch(start=CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
        try { fileTransport { call.execute() }.use { block(it) } } finally { watcher.cancel() }
    }
    suspend fun download(job: ProviderDownloadRequest,folder: String?,progress: suspend(EpubProgress)->Unit): SavedEpub=
        withContext(Dispatchers.IO) {
            val ctx=currentCoroutineContext()
            if(!job.exportAuthorized) throw EpubFailure("consent")
            if(job.providerId!="yandex" || !job.bookId.startsWith("TextSerial:")) throw EpubFailure("unavailable")
            if(!storage.hasAccess(folder)) throw EpubFailure("folder")
            val token=account.bookToken() ?: throw EpubFailure("auth")
            val uid=job.bookId.removePrefix("TextSerial:")
            var merged: File?=null
            var prepared: File?=null
            try {
                progress(EpubProgress("metadata"))
                val (contents,root)=retryFileNetwork(onRetry={
                    progress(EpubProgress("metadata_network_retry",job.bytesDownloaded,
                        chaptersDone=job.chaptersDone,chaptersTotal=job.chaptersTotal))
                }) {
                    try { provider.inspectSerial(job.bookId,token) }
                    catch(e: CatalogFailure) { throw EpubFailure(e.code) }
                }
                val book=root.optJSONObject("book") ?: root
                val export=book.optJSONObject("export")
                if(contents.readable!=true || book.opt("can_be_downloaded")==false || export?.opt("allowed")==false ||
                    contents.episodes.any { it.readable!=true || it.exportBlocked }) throw EpubFailure("denied")
                if(book.opt("encrypted")==true || book.opt("drm")==true ||
                    export?.opt("encrypted")==true || export?.opt("drm")==true) throw EpubFailure("protected")
                if(contents.episodes.isEmpty() || contents.total!=contents.episodes.size) throw EpubFailure("serial_incomplete")
                val count=contents.episodes.size
                val owner=cache.prepare(job.id,uid,token,contents.episodes)
                val files=mutableListOf<Pair<String,File>>()
                var total=0L
                val cover=YandexCoverPolicy.sourceCover(root)
                for(episode in contents.episodes) {
                    ctx.ensureActive()
                    if(episode.position>1) delay(1000)
                    val key=cache.identity(owner,episode)
                    val hit=cache.load(job.id,episode.position,key) { ctx.ensureActive() }
                    val url="https://api.bookmate.yandex.net/api/v5/books/"+episode.id+"/content/v4"
                    val request=Request.Builder().url(url).header("auth-token",token)
                        .header("User-Agent","BookFetch-Android/1").header("Accept","application/epub+zip")
                        .header("Accept-Encoding","identity").apply {
                            hit?.etag?.let { header("If-None-Match",it) }
                        }.build()
                    suspend fun report(bytes: Long,length: Long?) {
                        progress(EpubProgress("download",TransferBytes.add(total,bytes),chaptersDone=files.size,chaptersTotal=count,
                            chapterBytes=bytes,chapterTotalBytes=length,currentChapter=episode.position,coverUrl=cover))
                    }
                    val file=retryFileNetwork(onRetry={
                        progress(EpubProgress("transfer_network_retry",total,chaptersDone=files.size,
                            chaptersTotal=count,currentChapter=episode.position,coverUrl=cover))
                    }) {
                        report(0,null)
                        execute(client.newCall(request)) { response ->
                            ctx.ensureActive()
                            if(response.code==304 && hit?.etag!=null) {
                                EpubArchive.validate(hit.file) { ctx.ensureActive() }
                                return@execute hit.file
                            }
                            if(response.code!=200) throw EpubFailure(when(response.code) {
                                401 -> "books_401"
                                403 -> "books_403"
                                404 -> "unavailable"
                                429 -> "rate"
                                in 300..399 -> "redirect"
                                else -> if(transientFileStatus(response.code)) "network" else "invalid"
                            })
                            if(!response.header("Content-Encoding","identity").equals("identity",true)) throw EpubFailure("invalid")
                            val body=response.body ?: throw EpubFailure("invalid")
                            if(body.contentType()?.toString()?.substringBefore(';')?.equals("application/epub+zip",true)!=true)
                                throw EpubFailure("invalid")
                            val length=body.contentLength().takeIf { it>=0 }
                            if(length!=null && length !in 1..(Long.MAX_VALUE-total)) throw EpubFailure("invalid")
                            val temp=cache.temporary(job.id)
                            var normalized=temp
                            try {
                                TransferBytes.requireSpace(temp,length)
                                var done=0L;var last=0L
                                temp.outputStream().use { out ->
                                    body.byteStream().use { input ->
                                        val buf=ByteArray(65536)
                                        while(true) {
                                            ctx.ensureActive();val n=fileTransport { input.read(buf) };if(n<0) break
                                            done=TransferBytes.advance(done,n,length ?: (Long.MAX_VALUE-total),"invalid")
                                            out.write(buf,0,n)
                                            val now=android.os.SystemClock.elapsedRealtime()
                                            if(now-last>=250) { report(done,length);last=now }
                                        }
                                    }
                                    out.fd.sync()
                                }
                                if(length!=null && done!=length) throw EpubFailure("network")
                                if(done==0L) throw EpubFailure("invalid")
                                normalized=EpubArchive.normalize(temp) { ctx.ensureActive() }
                                TransferBytes.add(total,normalized.length())
                                java.io.RandomAccessFile(normalized,"rw").use { it.fd.sync() }
                                cache.commit(job.id,episode.position,key,normalized,response.header("ETag")) { ctx.ensureActive() }
                            } finally { temp.delete();if(normalized!=temp) normalized.delete() }
                        }
                    }
                    total=TransferBytes.add(total,file.length())
                    files.add(episode.title to file)
                    progress(EpubProgress("download",total,chaptersDone=files.size,chaptersTotal=count,coverUrl=cover))
                }
                progress(EpubProgress("prepare",total,chaptersDone=count,chaptersTotal=count))
                val target=cache.temporary(job.id)
                if(!target.delete()) throw EpubFailure("serial_cache")
                merged=target
                val details=YandexBookMetadata.epub(root).let { it.copy(title=it.title.ifBlank { job.title }) }
                val source="https://books.yandex.ru/serials/"+uid
                SerialEpubMerge.merge(files,target,details,source,diagnostic={ trace ->
                    android.util.Log.w("BookFetchSerial","merge_failed episode=${trace.episode} stage=${trace.stage} reason=${trace.reason} item=${trace.item} kind=${trace.kind} referenced=${trace.referenced} caseMatch=${trace.caseMatch}")
                }) { ctx.ensureActive() }
                val result=try {
                    EpubMetadata.prepare(target,details,source,job.title) { ctx.ensureActive() }
                } catch(e: EpubFailure) {
                    android.util.Log.w("BookFetchSerial","merge_failed episode=0 stage=metadata_prepare reason=epub_failure")
                    throw e
                }
                prepared=result.file
                progress(EpubProgress("save",total,chaptersDone=count,chaptersTotal=count))
                ctx.ensureActive()
                storage.saveEpub(folder,result.fileStem,result.file, jobId = job.id) { ctx.ensureActive() }
            } catch(e: CancellationException) { throw e }
            catch(e: CatalogFailure) { ctx.ensureActive();throw EpubFailure(e.code) }
            catch(e: EpubFailure) { ctx.ensureActive();throw e }
            catch(_: SecurityException) { ctx.ensureActive();throw EpubFailure("folder") }
            catch(_: IOException) { ctx.ensureActive();throw EpubFailure("serial_cache") }
            catch(_: Exception) { ctx.ensureActive();throw EpubFailure("serial_merge") }
            finally { prepared?.delete();merged?.delete() }
        }
}
