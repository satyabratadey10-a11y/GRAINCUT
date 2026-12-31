package com.example.data

import com.example.model.VideoProject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class ProjectRepository(private val dao: ProjectDao) {

    val projects: Flow<List<VideoProject>> = dao.observeAll().map { entities ->
        entities.mapNotNull { ProjectJsonCodec.decode(it.payloadJson) }
    }

    suspend fun save(project: VideoProject) {
        val stamped = project.copy(updatedAtMs = System.currentTimeMillis())
        dao.upsert(
            ProjectEntity(
                id = stamped.id,
                title = stamped.title,
                updatedAtMs = stamped.updatedAtMs,
                payloadJson = ProjectJsonCodec.encode(stamped)
            )
        )
    }

    suspend fun delete(projectId: String) {
        dao.deleteById(projectId)
    }
}
