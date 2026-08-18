package dev.nodeterm.android.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val json = Json { ignoreUnknownKeys = true }

/**
 * Parses the `projects.list` blob (desktop `listProjectsOutput`, src/main/index.ts):
 *
 *   <JSON Workspace v2>\n--NT-PROJECTS-SPLIT--\n<tmux session names>\n--NT-STATUS-SPLIT--\n<agent-status.json>
 */
data class ProjectsSnapshot(
    val activeProjectId: String?,
    val projects: List<Project>,
    val tmuxSessions: Set<String>,
    val agentStatus: Map<String, AgentNodeStatus>
) {
    data class Project(
        val id: String,
        val name: String,
        val closed: Boolean,
        val nodes: List<Node>
    )

    data class Node(
        val id: String,
        val kind: String,
        val title: String,
        val agentId: String?
    )

    data class AgentNodeStatus(
        val state: String?, // working | waiting | blocked | done
        val agentId: String?,
        val sessionId: String?,
        val name: String?,
        val updatedAt: Long?
    )

    companion object {
        private const val PROJECTS_SPLIT = "--NT-PROJECTS-SPLIT--"
        private const val STATUS_SPLIT = "--NT-STATUS-SPLIT--"

        fun parse(blob: String): ProjectsSnapshot {
            val a = blob.indexOf(PROJECTS_SPLIT)
            val b = blob.indexOf(STATUS_SPLIT)
            val wsJson = if (a >= 0) blob.substring(0, a).trim() else blob.trim()
            val sessionsPart = if (a >= 0) {
                val end = if (b >= 0) b else blob.length
                blob.substring(a + PROJECTS_SPLIT.length, end).trim()
            } else ""
            val statusPart = if (b >= 0) blob.substring(b + STATUS_SPLIT.length).trim() else ""

            val ws = runCatching { json.parseToJsonElement(wsJson).jsonObject }.getOrNull()
            val projects = ws?.get("projects")?.jsonArray?.mapNotNull { pEl ->
                val p = pEl as? JsonObject ?: return@mapNotNull null
                val nodes = p["nodes"]?.jsonArray?.mapNotNull { nEl ->
                    val n = nEl as? JsonObject ?: return@mapNotNull null
                    Node(
                        id = n["id"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                        kind = n["kind"]?.jsonPrimitive?.content ?: "terminal",
                        title = n["title"]?.jsonPrimitive?.content ?: "",
                        agentId = n["agentId"]?.jsonPrimitive?.content
                            ?: (n["data"] as? JsonObject)?.get("agentId")?.jsonPrimitive?.content
                    )
                } ?: emptyList()
                Project(
                    id = p["id"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                    name = p["name"]?.jsonPrimitive?.content ?: "untitled",
                    closed = p["closed"]?.jsonPrimitive?.content == "true",
                    nodes = nodes
                )
            } ?: emptyList()

            val tmux = sessionsPart.lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()

            val status = mutableMapOf<String, AgentNodeStatus>()
            runCatching {
                val mirror = json.parseToJsonElement(statusPart).jsonObject
                (mirror["nodes"] as? JsonObject)?.forEach { (nodeId, el) ->
                    val o = el as? JsonObject ?: return@forEach
                    status[nodeId] = AgentNodeStatus(
                        state = o["state"]?.jsonPrimitive?.content,
                        agentId = o["agentId"]?.jsonPrimitive?.content,
                        sessionId = o["sessionId"]?.jsonPrimitive?.content,
                        name = o["name"]?.jsonPrimitive?.content,
                        updatedAt = o["updatedAt"]?.jsonPrimitive?.content?.toLongOrNull()
                    )
                }
            }
            return ProjectsSnapshot(
                activeProjectId = ws?.get("activeProjectId")?.jsonPrimitive?.content,
                projects = projects,
                tmuxSessions = tmux,
                agentStatus = status
            )
        }
    }
}
