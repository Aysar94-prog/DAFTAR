package app.daftar.designsystem

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

@Preview(name = "Light", locale = "ar", showBackground = true)
@Preview(name = "Dark", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Preview(name = "Font 200%", locale = "ar", fontScale = 2f, showBackground = true)
@Composable
private fun DesignSystemCatalogPreview() {
    DaftarTheme {
        Surface {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusChip(FinancialStatus.MoneyIn, "دخل")
                    StatusChip(FinancialStatus.MoneyOut, "مصروف")
                    StatusChip(FinancialStatus.Upcoming, "قادم")
                    StatusChip(FinancialStatus.Review, "للمراجعة")
                    StatusChip(FinancialStatus.Assumed, "مدفوع افتراضياً")
                }
                DaftarCard(title = "الرصيد المسجَّل") {
                    Text("ليس رصيد البنك")
                }
                LoadingSkeleton(loadingLabel = "جاري التحميل")
                EmptyState(message = "ابدأ بتسجيل أول مصروف", actionText = "إضافة مصروف", onAction = {})
                PrimaryBottomButton(text = "حفظ", onClick = {})
            }
        }
    }
}
