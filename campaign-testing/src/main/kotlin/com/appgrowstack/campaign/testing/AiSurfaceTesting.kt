package com.appgrowstack.campaign.testing

import com.appgrowstack.campaign.AiSurfaceRequest
import com.appgrowstack.campaign.AiSurfaceSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

public class FakeAiSurfaceSource(
    @Volatile public var person: String? = "uid:u1",
    public var token: suspend () -> String? = { "user" },
    public var answer: suspend FlowCollector<ByteArray>.(AiSurfaceRequest) -> Unit = { emit(DONE.toByteArray()) },
) : AiSurfaceSource {
    public val tokens: MutableList<String> = CopyOnWriteArrayList()
    public val asked: MutableList<AiSurfaceRequest> = CopyOnWriteArrayList()
    public val reported: MutableList<String> = CopyOnWriteArrayList()
    private val open = AtomicInteger()

    public val openCount: Int get() = open.get()

    override fun person(): String? = person

    override suspend fun userToken(): String? = token()

    override fun compose(request: AiSurfaceRequest, userToken: String): Flow<ByteArray> = flow {
        asked += request
        tokens += userToken
        open.incrementAndGet()
        try {
            answer(request)
        } finally {
            open.decrementAndGet()
        }
    }

    override suspend fun reportBad(call: String, userToken: String) {
        reported += call
    }

    public companion object {
        public const val CALL: String = "aic_A1b2C3d4E5f6G7h8I9j0"
        public const val STARTED: String = "data: {\"type\":\"RUN_STARTED\",\"runId\":\"$CALL\",\"protocolVersion\":\"1.0\"}\n\n"
        public const val FIRST: String = "data: {\"type\":\"ACTIVITY_SNAPSHOT\",\"activityType\":\"a2ui-surface\",\"content\":{\"a2ui_operations\":[" +
            "{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\"}}]}}\n\n"
        public const val NEXT: String = "data: {\"type\":\"ACTIVITY_DELTA\",\"activityType\":\"a2ui-surface\",\"patch\":[" +
            "{\"op\":\"add\",\"path\":\"/a2ui_operations/-\",\"value\":{\"version\":\"1.0\",\"updateComponents\":{\"surfaceId\":\"main\"}}}]}\n\n"
        public const val FINISHED: String = "data: {\"type\":\"RUN_FINISHED\"}\n\n"
        public const val DONE: String = STARTED + FIRST + NEXT + FINISHED
    }
}
