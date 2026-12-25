package com.xiyunmn.cwmhook.feature.listening.playback

/** 进程间只传当前朗读片段、配置及媒体指令。Bundle 中只使用系统支持的类型。 */
internal object SpeechChannel {
    const val CONNECT = 1
    const val READY = 2
    const val SPEAK = 3
    const val SILENCE = 4
    const val CLOSE = 5
    const val RANGE = 6
    const val DONE = 7
    const val ERROR = 8
    const val HOLD = 9

    const val PLAY = 10
    const val PAUSE = 11
    const val NEXT = 12
    const val PREVIOUS = 13
    const val STOP = 14
    const val INTERRUPTED = 15
    const val CONTINUE = 16
    const val REPLAY = 17
    const val RESUMED = 18
    const val PREPARING = 19
    const val SERVICE_AVAILABLE = 20
    const val START_FAILED = 21

    const val RETURN_TO_HOST = "returnToHost"
    const val CALLBACK = "callback"
    const val BOOK = "book"
    const val CHAPTER = "chapter"
    const val TEXT = "text"
    const val ENGINE = "engine"
    const val VOICE = "voice"
    const val SOURCE = "source"
    const val SPEED = "speed"
    const val END = "end"
    const val REASON = "reason"
}
