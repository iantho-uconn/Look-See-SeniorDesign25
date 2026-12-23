package looksee.angelll.com.uifiles

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.Receipt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.net.HttpURLConnection
import java.net.URL
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Currency
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import looksee.angelll.com.models.AppAttestService
import looksee.angelll.com.ui.theme.LookSeeBlue
import looksee.angelll.com.viewmodels.AuthViewModel
import org.json.JSONObject

private data class BillingHistorySummary(
    val totalSpentCents: Int,
    val transactionCount: Int,
    val currency: String,
    val activePlanYears: Int,
    val activePlanCents: Int,
    val subscriptionExpiresAt: Long,
    val cancelAtPeriodEnd: Boolean,
    val isFreeTrial: Boolean,
    val tokenBalance: Int,
)

private data class BillingTransaction(
    val id: String,
    val referenceId: String,
    val title: String,
    val subtitle: String,
    val category: String,
    val status: String,
    val amountCents: Int,
    val amountRefundedCents: Int,
    val currency: String,
    val createdAt: Long,
    val paymentMethod: String,
    val tokens: Int,
    val receiptUrl: String,
)

private enum class BillingFilter(val label: String) {
    ALL("All"),
    PLANS("Plans"),
    TOKENS("Tokens"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionHistoryView(
    vm: AuthViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var transactions by remember { mutableStateOf<List<BillingTransaction>>(emptyList()) }
    var summary by remember { mutableStateOf<BillingHistorySummary?>(null) }
    var partialWarning by remember { mutableStateOf<String?>(null) }
    var selectedFilter by remember { mutableStateOf(BillingFilter.ALL) }
    var selectedReceipt by remember { mutableStateOf<BillingTransaction?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val filteredTransactions = remember(transactions, selectedFilter) {
        when (selectedFilter) {
            BillingFilter.ALL -> transactions
            BillingFilter.PLANS -> transactions.filter { it.category == "subscription" || it.category == "trial" }
            BillingFilter.TOKENS -> transactions.filter { it.category == "token_pack" }
        }
    }

    fun loadHistory() {
        coroutineScope.launch {
            isLoading = true
            errorMessage = null

            val idToken = vm.fetchIdToken()
            if (idToken.isBlank()) {
                errorMessage = "Please sign in again to view your transactions."
                isLoading = false
                return@launch
            }

            val result = withContext(Dispatchers.IO) {
                var conn: HttpURLConnection? = null
                try {
                    val payload = JSONObject().apply {
                        put("purchaseType", "billing_history")
                        if (vm.userId.isNotBlank()) put("userId", vm.userId)
                    }.toString().toByteArray(Charsets.UTF_8)

                    val securityHeaders = AppAttestService.buildSecurityHeaders(context, payload)
                    conn = (URL("https://d11vl3v9w133rh.cloudfront.net/checkout").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 15_000
                        readTimeout = 20_000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        setRequestProperty("Accept", "application/json")
                        setRequestProperty("Authorization", "Bearer $idToken")
                        securityHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
                    }
                    conn.outputStream.use { it.write(payload) }

                    val code = conn.responseCode
                    val body = if (code in 200..299) {
                        conn.inputStream.bufferedReader().use { it.readText() }
                    } else {
                        conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    }

                    if (code !in 200..299) {
                        val serverErr = runCatching {
                            JSONObject(body).optString("error").takeIf { it.isNotBlank() }
                        }.getOrNull()
                        Result.failure(Exception(serverErr ?: "Server returned status $code."))
                    } else {
                        val root = JSONObject(body)
                        val txArray = root.optJSONArray("transactions")
                        val parsedTxns = mutableListOf<BillingTransaction>()
                        if (txArray != null) {
                            for (i in 0 until txArray.length()) {
                                val obj = txArray.optJSONObject(i) ?: continue
                                parsedTxns.add(
                                    BillingTransaction(
                                        id = obj.optString("id", "txn_$i"),
                                        referenceId = obj.optString("referenceId", ""),
                                        title = obj.optString("title", "LookSee Purchase"),
                                        subtitle = obj.optString("subtitle", ""),
                                        category = obj.optString("category", ""),
                                        status = obj.optString("status", ""),
                                        amountCents = obj.optInt("amountCents", 0),
                                        amountRefundedCents = obj.optInt("amountRefundedCents", 0),
                                        currency = obj.optString("currency", "USD"),
                                        createdAt = obj.optLong("createdAt", 0L),
                                        paymentMethod = obj.optString("paymentMethod", ""),
                                        tokens = obj.optInt("tokens", 0),
                                        receiptUrl = obj.optString("receiptUrl", ""),
                                    )
                                )
                            }
                        }

                        val sumObj = root.optJSONObject("summary")
                        val parsedSummary = sumObj?.let { s ->
                            BillingHistorySummary(
                                totalSpentCents = s.optInt("totalSpentCents", 0),
                                transactionCount = s.optInt("transactionCount", parsedTxns.size),
                                currency = s.optString("currency", "USD"),
                                activePlanYears = s.optInt("activePlanYears", 0),
                                activePlanCents = s.optInt("activePlanCents", 0),
                                subscriptionExpiresAt = s.optLong("subscriptionExpiresAt", 0L),
                                cancelAtPeriodEnd = s.optBoolean("cancelAtPeriodEnd", false),
                                isFreeTrial = s.optBoolean("isFreeTrial", false),
                                tokenBalance = s.optInt("tokenBalance", vm.tokenBalance),
                            )
                        }
                        val warning = root.optString("partialWarning", "").takeIf { it.isNotBlank() }
                        Result.success(Triple(parsedTxns, parsedSummary, warning))
                    }
                } catch (e: Exception) {
                    Result.failure(e)
                } finally {
                    conn?.disconnect()
                }
            }

            result.onSuccess { (txns, sum, warn) ->
                transactions = txns
                summary = sum
                partialWarning = warn
                isLoading = false
            }.onFailure { err ->
                errorMessage = err.localizedMessage ?: "Failed to load transaction history."
                isLoading = false
            }
        }
    }

    LaunchedEffect(Unit) {
        loadHistory()
    }

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                title = { Text("Transaction History", color = Color.White, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                },
                actions = {
                    IconButton(onClick = { loadHistory() }, enabled = !isLoading) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = LookSeeBlue)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
            )
        },
    ) { paddingValues ->
        PullToRefreshBox(
            isRefreshing = isLoading && transactions.isNotEmpty(),
            onRefresh = { loadHistory() },
            modifier = Modifier.fillMaxSize().padding(paddingValues),
        ) {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                summary?.let { sum ->
                    item {
                        BillingSummaryCard(summary = sum)
                    }
                }

                partialWarning?.let { warn ->
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFFFF9F0A).copy(alpha = 0.14f))
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFFF9F0A), modifier = Modifier.size(18.dp))
                            Text(warn, fontSize = 13.sp, color = Color.LightGray)
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF1C1C1E))
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        BillingFilter.entries.forEach { filter ->
                            val selected = selectedFilter == filter
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (selected) LookSeeBlue else Color.Transparent)
                                    .clickable { selectedFilter = filter }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = filter.label,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selected) Color.White else Color.Gray,
                                )
                            }
                        }
                    }
                }

                when {
                    isLoading && transactions.isEmpty() -> {
                        item {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator(color = LookSeeBlue)
                                Text("Loading transaction history...", fontSize = 14.sp, color = Color.Gray)
                            }
                        }
                    }
                    errorMessage != null && transactions.isEmpty() -> {
                        item {
                            LookSeeCard(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFF9F0A), modifier = Modifier.size(28.dp))
                                    Text("Couldn’t load transactions", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                    Text(errorMessage ?: "", fontSize = 13.sp, color = Color.Gray, textAlign = TextAlign.Center)
                                    Button(
                                        onClick = { loadHistory() },
                                        colors = ButtonDefaults.buttonColors(containerColor = LookSeeBlue),
                                    ) {
                                        Text("Try Again", fontWeight = FontWeight.Bold, color = Color.White)
                                    }
                                }
                            }
                        }
                    }
                    filteredTransactions.isEmpty() -> {
                        item {
                            LookSeeCard(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(Icons.Default.Receipt, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(30.dp))
                                    Text("No transactions yet", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                    Text(
                                        "Payments, subscriptions, and token pack receipts will appear here.",
                                        fontSize = 13.sp,
                                        color = Color.Gray,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                    else -> {
                        items(filteredTransactions, key = { it.id }) { txn ->
                            TransactionCard(txn = txn, onViewReceipt = { selectedReceipt = txn })
                        }
                    }
                }
            }
        }
    }

    selectedReceipt?.let { txn ->
        TransactionReceiptDialog(
            transaction = txn,
            userEmail = vm.userEmail,
            onDismiss = { selectedReceipt = null },
        )
    }
}

@Composable
private fun BillingSummaryCard(summary: BillingHistorySummary) {
    LookSeeCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("TOTAL SPENT", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.Gray)
                    Text(
                        formatBillingCurrency(summary.totalSpentCents, summary.currency),
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("TOKENS", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.Gray)
                    Text(
                        summary.tokenBalance.toString(),
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFFF9F0A),
                    )
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Transactions", fontSize = 13.sp, color = Color.Gray)
                Text("${summary.transactionCount}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            }

            if (summary.subscriptionExpiresAt > 0L) {
                val dateLabel = when {
                    summary.isFreeTrial -> "Trial ends"
                    summary.cancelAtPeriodEnd -> "Access ends"
                    else -> "Renews"
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(dateLabel, fontSize = 13.sp, color = Color.Gray)
                    Text(
                        formatEpochDateOnly(summary.subscriptionExpiresAt),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (summary.cancelAtPeriodEnd) Color(0xFFFF9F0A) else Color(0xFF32D74B),
                    )
                }
            }
        }
    }
}

@Composable
private fun TransactionCard(
    txn: BillingTransaction,
    onViewReceipt: () -> Unit,
) {
    val accent = transactionColor(txn.category)
    val icon = transactionIcon(txn.category)
    val (statusLabel, statusColor) = transactionStatusMeta(txn.status)
    val isRefunded = txn.status.equals("refunded", ignoreCase = true)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFF1C1C1E))
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    txn.title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (txn.createdAt > 0L) {
                    Text(formatEpochDateTime(txn.createdAt), fontSize = 12.sp, color = Color.Gray)
                }
                if (txn.subtitle.isNotBlank()) {
                    Text(txn.subtitle, fontSize = 12.sp, color = Color.Gray)
                }
            }

            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = displayTransactionAmount(txn),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isRefunded) Color.Gray else Color.White,
                    textDecoration = if (isRefunded) TextDecoration.LineThrough else TextDecoration.None,
                )
                Text(
                    text = statusLabel,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = statusColor,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(statusColor.copy(alpha = 0.14f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), color = Color.White.copy(alpha = 0.08f))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onViewReceipt() }
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.Default.Receipt, contentDescription = null, tint = LookSeeBlue, modifier = Modifier.size(16.dp))
            Text("View Receipt", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = LookSeeBlue, modifier = Modifier.weight(1f))
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun TransactionReceiptDialog(
    transaction: BillingTransaction,
    userEmail: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var copiedRef by remember(transaction.id) { mutableStateOf(false) }
    val accent = transactionColor(transaction.category)
    val icon = transactionIcon(transaction.category)
    val (statusLabel, statusColor) = transactionStatusMeta(transaction.status)
    val isRefunded = transaction.status.equals("refunded", ignoreCase = true)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 24.dp),
            shape = RoundedCornerShape(22.dp),
            color = Color(0xFF141416),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF1C1C1E))
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(accent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(26.dp))
                    }
                    Text("INFORMATION OUTPOST, LLC", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.Gray)
                    Text(
                        transaction.title,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = displayTransactionAmount(transaction),
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isRefunded) Color.Gray else Color.White,
                        textDecoration = if (isRefunded) TextDecoration.LineThrough else TextDecoration.None,
                    )
                    Text(
                        text = statusLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = statusColor,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(statusColor.copy(alpha = 0.16f))
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF1C1C1E)),
                ) {
                    ReceiptDetailRow("Item", transaction.title)
                    if (transaction.createdAt > 0L) {
                        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                        ReceiptDetailRow("Date", formatEpochDateOnly(transaction.createdAt))
                        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                        ReceiptDetailRow("Time", formatEpochTimeOnly(transaction.createdAt))
                    }
                    HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                    ReceiptDetailRow(
                        "Payment Method",
                        transaction.paymentMethod.ifBlank { "Card on file" },
                    )
                    if (transaction.tokens > 0) {
                        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                        ReceiptDetailRow("Tokens Included", "+${transaction.tokens}")
                    }
                    if (transaction.amountRefundedCents > 0) {
                        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                        ReceiptDetailRow(
                            "Refunded",
                            formatBillingCurrency(transaction.amountRefundedCents, transaction.currency),
                        )
                    }
                    if (userEmail.isNotBlank()) {
                        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                        ReceiptDetailRow("Account", userEmail)
                    }
                    if (transaction.referenceId.isNotBlank()) {
                        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("Reference", fontSize = 13.sp, color = Color.Gray)
                            Spacer(Modifier.weight(1f))
                            Text(
                                transaction.referenceId,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 160.dp),
                            )
                            IconButton(
                                onClick = {
                                    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cb?.setPrimaryClip(ClipData.newPlainText("Receipt Reference", transaction.referenceId))
                                    copiedRef = true
                                },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = if (copiedRef) Icons.Default.Check else Icons.Default.ContentCopy,
                                    contentDescription = "Copy reference",
                                    tint = if (copiedRef) Color(0xFF32D74B) else LookSeeBlue,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }

                if (transaction.receiptUrl.startsWith("http://") || transaction.receiptUrl.startsWith("https://")) {
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(transaction.receiptUrl)))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = LookSeeBlue),
                    ) {
                        Icon(Icons.Default.Link, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Open Full Receipt", fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }

                OutlinedButton(
                    onClick = {
                        val subject = Uri.encode("Receipt Inquiry (${transaction.referenceId.ifBlank { transaction.id }})")
                        val mailUri = Uri.parse("mailto:looksee.support@informationoutpost.com?subject=$subject")
                        runCatching { context.startActivity(Intent(Intent.ACTION_SENDTO, mailUri)) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Default.Email, contentDescription = null, tint = LookSeeBlue, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Contact Support", color = LookSeeBlue, fontWeight = FontWeight.SemiBold)
                }

                TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                    Text("Done", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun ReceiptDetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 13.sp, color = Color.Gray)
        Spacer(Modifier.width(12.dp))
        Text(
            value,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            textAlign = TextAlign.End,
        )
    }
}

private fun transactionIcon(category: String): ImageVector = when (category) {
    "token_pack" -> Icons.Default.LocalOffer
    "trial" -> Icons.Default.Star
    "subscription" -> Icons.Default.AccountBalanceWallet
    else -> Icons.Default.CreditCard
}

private fun transactionColor(category: String): Color = when (category) {
    "token_pack" -> Color(0xFFFF9F0A)
    "trial" -> Color(0xFFAF52DE)
    "subscription" -> LookSeeBlue
    else -> Color.Gray
}

private fun transactionStatusMeta(status: String): Pair<String, Color> = when (status.lowercase(Locale.US)) {
    "paid" -> "Paid" to Color(0xFF32D74B)
    "trial" -> "Free Trial" to Color(0xFFAF52DE)
    "refunded" -> "Refunded" to Color(0xFFFF9F0A)
    "partially_refunded" -> "Partial Refund" to Color(0xFFFF9F0A)
    "pending" -> "Pending" to Color(0xFFFFD60A)
    "failed" -> "Failed" to Color(0xFFFF453A)
    else -> status.replaceFirstChar { it.uppercase() } to Color.Gray
}

private fun displayTransactionAmount(txn: BillingTransaction): String {
    if (txn.status.equals("trial", ignoreCase = true) && txn.amountCents == 0) return "$0.00"
    if (txn.amountCents == 0 && txn.tokens > 0) return "+${txn.tokens} tok"
    return formatBillingCurrency(txn.amountCents, txn.currency)
}

private fun formatBillingCurrency(cents: Int, currency: String): String {
    val amount = cents / 100.0
    val code = currency.trim().uppercase(Locale.US).ifEmpty { "USD" }
    return runCatching {
        NumberFormat.getCurrencyInstance(Locale.US).apply {
            this.currency = Currency.getInstance(code)
        }.format(amount)
    }.getOrElse {
        String.format(Locale.US, "$%.2f", amount)
    }
}

private fun formatEpochDateTime(epochSeconds: Long): String {
    val fmt = SimpleDateFormat("MMM d, yyyy · h:mm a", Locale.getDefault())
    return fmt.format(Date(epochSeconds * 1000L))
}

private fun formatEpochDateOnly(epochSeconds: Long): String {
    val fmt = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
    return fmt.format(Date(epochSeconds * 1000L))
}

private fun formatEpochTimeOnly(epochSeconds: Long): String {
    val fmt = SimpleDateFormat("h:mm a z", Locale.getDefault())
    return fmt.format(Date(epochSeconds * 1000L))
}
