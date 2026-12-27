package car.salt.player

import java.io.FileNotFoundException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal object PlaybackFailure {
    @JvmStatic
    fun player(what: Int, extra: Int, remote: Boolean): String = when {
        what == 100 -> "系统媒体服务异常"
        extra == -1010 -> "格式限制：系统不支持该编码或编码参数"
        extra == -1007 -> "媒体数据异常：码流或容器不符合规范，可能损坏"
        extra == -110 -> "读取或播放准备超时"
        extra == -1004 -> if (remote) "网络或服务器音频读取失败" else "文件数据读取失败，尚不能判定格式问题"
        what == 200 -> "流式播放兼容限制：容器不适合渐进播放"
        else -> "播放器未明确报告原因，需结合文件读取与兼容重试记录"
    }

    @JvmStatic
    fun exception(error: Throwable, stage: String?): String {
        var cause: Throwable? = error
        while (cause != null) {
            when (cause) {
                is SourceAccess.Unavailable -> return when (cause.problem) {
                    SourceAccess.Problem.WAIT_FOR_VOLUME -> "音乐所在存储卷尚未就绪"
                    SourceAccess.Problem.AUTHORIZATION -> "文件权限不足或授权失效"
                    SourceAccess.Problem.FILE_MISSING -> "音乐目录可读，但找不到这首歌"
                    SourceAccess.Problem.UNKNOWN -> "本地文件暂不可读，原因待核对"
                }
                is SecurityException -> return "文件权限不足或授权失效"
                is FileNotFoundException -> return "文件无法打开：路径、挂载或访问权限异常"
                is UnknownHostException -> return "服务器域名无法解析"
                is SocketTimeoutException -> return "网络读取超时"
                is ConnectException -> return "无法连接服务器"
                is SSLException -> return "服务器安全连接失败"
            }
            cause = cause.cause
        }
        return when (error.message) {
            "可用存储空间不足" -> "资源不足：缓存或解码所需存储空间不足"
            "APE 格式参数超限" -> "格式限制：APE 解码参数超出当前支持范围"
            "APE 数据不完整" -> "媒体数据异常：APE 数据不完整"
            else -> when (stage) {
                "软件解码" -> "软件解码失败：兼容性、媒体数据或资源问题，尚未确定"
                "兼容文件复制" -> "文件读取或缓存写入失败，尚不能判定格式问题"
                else -> "数据源打开或播放器初始化失败，尚未确定原因"
            }
        }
    }
}
