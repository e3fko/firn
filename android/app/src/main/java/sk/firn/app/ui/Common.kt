package sk.firn.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Zoznam na stred s obmedzenou šírkou, aby sa na tablete riadky neroztiahli. */
@Composable
fun Page(content: LazyListScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Okraje patria zoznamu, aby sa dal posúvať aj vedľa mapy, ktorá si dotyky berie sama.
        val side = maxOf(16.dp, (maxWidth - 760.dp) / 2)
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(side, 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
fun Title(text: String) =
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)

@Composable
fun Subtitle(text: String) =
    Text(text, Modifier.padding(top = 12.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)

@Composable
fun Muted(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, color = color, style = MaterialTheme.typography.bodyMedium)

@Composable
fun Panel(onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    val body: @Composable ColumnScope.() -> Unit = {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }
    if (onClick == null) Card(Modifier.fillMaxWidth(), colors = colors, content = body)
    else Card(onClick, Modifier.fillMaxWidth(), colors = colors, content = body)
}

/** Dvojice názov–hodnota po dvoch v riadku. */
@Composable
fun Facts(vararg facts: Pair<String, String>) {
    for (pair in facts.toList().chunked(2)) {
        Row(Modifier.fillMaxWidth()) {
            for ((label, value) in pair) {
                Column(Modifier.weight(1f)) {
                    Muted(label)
                    Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
            }
            if (pair.size == 1) Box(Modifier.weight(1f))
        }
    }
}
