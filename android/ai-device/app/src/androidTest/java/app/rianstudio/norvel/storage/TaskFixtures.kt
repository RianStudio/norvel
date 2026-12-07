package app.rianstudio.norvel.storage

import java.util.UUID

internal suspend fun DeviceStore.cancelLocalTask(id: String): DraftTask {
    val task = localTaskDetail(id).task
    return changeLocalTask(UUID.fromString(id), task.instructionRevision, TaskChange.Cancel) {}
}

internal suspend fun DeviceStore.listLocalTasks(after: DraftTask?, limit: Int, query: String = "") =
    localTaskSummaries(after?.pageCursor, limit, query).page.map { it.task }
