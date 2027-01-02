package com.shounak.localmeshai.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.shounak.localmeshai.ai.image.bonsai.BonsaiDiagnostics
import com.shounak.localmeshai.utils.SolusGlassOutlinedButton

/** "Copy diagnostics" for a failed Bonsai image run; draws nothing for any other error. */
@Composable
fun BonsaiCopyDiagnosticsAction(errorText: String) {
    if (!BonsaiDiagnostics.isBonsaiFailure(errorText)) return
    val context = LocalContext.current
    SolusGlassOutlinedButton(
        onClick = { copyBonsaiDiagnostics(context, errorText) },
        accentColor = MaterialTheme.colorScheme.primary,
        shape = RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
        modifier = Modifier.height(30.dp)
    ) {
        Icon(AppIcons.Copy, contentDescription = null, modifier = Modifier.size(13.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text("Copy diagnostics", style = MaterialTheme.typography.labelSmall)
    }
}

private fun copyBonsaiDiagnostics(context: Context, errorText: String) {
    val report = BonsaiDiagnostics.lastReport(context)?.let { "$errorText\n\n$it" } ?: errorText
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("Solus Bonsai diagnostics", report))
    Toast.makeText(context, "Diagnostics copied", Toast.LENGTH_SHORT).show()
}
