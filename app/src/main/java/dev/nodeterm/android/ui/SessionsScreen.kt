package dev.nodeterm.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.nodeterm.android.model.ProjectsSnapshot
import dev.nodeterm.android.net.ConnState
import dev.nodeterm.android.net.ConnectionManager

@Composable
fun SessionsScreen(onOpenTerminal: (nodeId: String, title: String) -> Unit, onUnpair: () -> Unit) {
    val state by ConnectionManager.state.collectAsState()
    val snapshot by ConnectionManager.snapshot.collectAsState()

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Sessions", style = MaterialTheme.typography.headlineMedium)
            Row {
                TextButton(onClick = { ConnectionManager.refresh() }) { Text("Refresh") }
                TextButton(onClick = onUnpair) { Text("Unpair") }
            }
        }
        Spacer(Modifier.height(8.dp))
        when (val s = state) {
            is ConnState.Connecting -> StatusLine("Connecting to the relay…", Color(0xFFFFCC00))
            is ConnState.AwaitingApproval ->
                StatusLine("Waiting for approval on the desktop — verify code ${s.sas}", Color(0xFFFFCC00))
            is ConnState.Ready -> StatusLine("Connected", Color(0xFF34C759))
            is ConnState.Failed -> StatusLine("Connection failed: ${s.reason}", Color(0xFFFF3B30))
            is ConnState.Disconnected -> StatusLine("Disconnected", Color.Gray)
        }
        Spacer(Modifier.height(12.dp))

        val projects = snapshot?.projects?.filter { !it.closed } ?: emptyList()
        val status = snapshot?.agentStatus ?: emptyMap()
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            projects.forEach { project ->
                val terminals = project.nodes.filter { it.kind == "terminal" }
                if (terminals.isEmpty()) return@forEach
                item(key = "p-${project.id}") {
                    Text(
                        project.name,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                    )
                }
                items(terminals, key = { "${project.id}-${it.id}" }) { node ->
                    SessionCard(node, status[node.id]) {
                        onOpenTerminal(node.id, node.title.ifBlank { node.agentId ?: "terminal" })
                    }
                }
            }
            if (projects.isEmpty()) {
                item {
                    Text(
                        "No sessions yet — waiting for the desktop to share its canvas.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusLine(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SessionCard(
    node: ProjectsSnapshot.Node,
    status: ProjectsSnapshot.AgentNodeStatus?,
    onClick: () -> Unit
) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(node.title.ifBlank { node.agentId ?: "terminal" }, style = MaterialTheme.typography.bodyLarge)
                val sub = listOfNotNull(node.agentId, status?.name).joinToString(" · ")
                if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
            status?.state?.let { StateBadge(it) }
        }
    }
}

@Composable
private fun StateBadge(state: String) {
    // Same buckets as the desktop: done/waiting/blocked = the user's turn, working = running.
    val (label, color) = when (state) {
        "working" -> "RUNNING" to Color(0xFF0A84FF)
        "waiting", "blocked", "done" -> "NEEDS YOU" to Color(0xFFFF9F0A)
        else -> return
    }
    Box(
        Modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.18f))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = color)
    }
}
