@file:OptIn(ExperimentalMaterial3Api::class)

package com.smartparking.app.ui.screens.membership

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.smartparking.app.data.local.SmartParkingDatabase
import com.smartparking.app.data.local.entity.MembershipEntity
import com.smartparking.app.hardware.printer.UniversalHardwareService
import com.smartparking.app.license.PbLicenseService
import com.smartparking.app.sync.ParkingSyncService
import com.smartparking.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * VIP & Season Membership Directory (Read-Only + Thermal Card Print).
 * All adding, editing, renewing, and deleting of VIP passes is strictly
 * controlled from the Client Web Portal (parking.devika77.com.np).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MembershipScreen(
    navController: NavController
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val database = remember { SmartParkingDatabase.getInstance(context) }
    val hardwareService = remember { UniversalHardwareService.getInstance(context) }
    val licenseService = remember { PbLicenseService.getInstance(context) }

    var searchQuery by remember { mutableStateOf("") }
    var selectedFilterTab by remember { mutableStateOf("ALL") } // ALL, ACTIVE, EXPIRING, EXPIRED, VIP
    var isSyncing by remember { mutableStateOf(false) }

    val allMembers by database.membershipDao().getAllMembershipsFlow().collectAsState(initial = emptyList())
    val now = System.currentTimeMillis()

    // Auto-pull latest VIP passes from Client Portal when opening screen
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            ParkingSyncService.getInstance(context).syncWithCloud()
        }
    }

    val filteredMembers = remember(allMembers, searchQuery, selectedFilterTab) {
        allMembers.filter { member ->
            val matchesQuery = searchQuery.isBlank() ||
                    member.fullName.contains(searchQuery, ignoreCase = true) ||
                    member.vehicleNumber.contains(searchQuery, ignoreCase = true) ||
                    member.phone.contains(searchQuery, ignoreCase = true) ||
                    member.memberNumber.contains(searchQuery, ignoreCase = true)

            val isExpired = member.endDate < now || !member.isActive
            val isExpiringSoon = !isExpired && (member.endDate - now) <= (7 * 24 * 3600 * 1000L)

            val matchesTab = when (selectedFilterTab) {
                "ACTIVE" -> !isExpired
                "EXPIRING" -> isExpiringSoon
                "EXPIRED" -> isExpired
                "VIP" -> member.planType.equals("VIP", ignoreCase = true) || member.planType.equals("VIP_PASS", ignoreCase = true)
                else -> true
            }

            matchesQuery && matchesTab
        }
    }

    val totalMembers = allMembers.size
    val activeMembersCount = allMembers.count { it.isActive && it.endDate >= now }
    val expiredMembersCount = allMembers.count { !it.isActive || it.endDate < now }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "VIP Memberships",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "View synced passes & print card",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { navController.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            if (!isSyncing) {
                                isSyncing = true
                                coroutineScope.launch {
                                    val res = withContext(Dispatchers.IO) {
                                        ParkingSyncService.getInstance(context).syncWithCloud()
                                    }
                                    isSyncing = false
                                    Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    ) {
                        if (isSyncing) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Sync, contentDescription = "Sync VIP Passes", tint = PrimaryBlue)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(modifier = Modifier.height(2.dp))

            // 0. Portal-Managed Read-Only Notice
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = PrimaryBlue.copy(alpha = 0.08f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudSync,
                        contentDescription = null,
                        tint = PrimaryBlue,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Add, edit, or delete VIP passes from your Client Portal. App is view & card print only.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 15.sp
                    )
                }
            }

            // 1. Metric Overview Counters (Uniform Equal-Height Boxes)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MetricChip(
                    modifier = Modifier.weight(1f),
                    title = "Total",
                    value = totalMembers.toString(),
                    color = PrimaryBlue
                )
                MetricChip(
                    modifier = Modifier.weight(1f),
                    title = "Active",
                    value = activeMembersCount.toString(),
                    color = SuccessGreen
                )
                MetricChip(
                    modifier = Modifier.weight(1f),
                    title = "Expired",
                    value = expiredMembersCount.toString(),
                    color = if (expiredMembersCount > 0) ErrorRed else TextSecondary
                )
            }

            // 2. Search Box
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = {
                    Text(
                        text = "Search plate, name, phone, or ID",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = PrimaryBlue) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear")
                        }
                    }
                },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = PrimaryBlue,
                    unfocusedBorderColor = BorderLight
                )
            )

            // 3. Filter Tabs
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                val tabs = listOf("ALL", "ACTIVE", "EXPIRING", "EXPIRED", "VIP")
                items(tabs) { tab ->
                    val isSelected = selectedFilterTab == tab
                    FilterChip(
                        selected = isSelected,
                        onClick = { selectedFilterTab = tab },
                        label = {
                            Text(
                                text = when (tab) {
                                    "ALL" -> "All ($totalMembers)"
                                    "ACTIVE" -> "Active ($activeMembersCount)"
                                    "EXPIRING" -> "Expiring"
                                    "EXPIRED" -> "Expired ($expiredMembersCount)"
                                    "VIP" -> "VIP Only"
                                    else -> tab
                                },
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = PrimaryBlue.copy(alpha = 0.15f),
                            selectedLabelColor = PrimaryBlue
                        )
                    )
                }
            }

            // 4. Members List
            if (filteredMembers.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 20.dp)
                    ) {
                        Text(text = "👑", fontSize = 44.sp)
                        Text(
                            text = if (searchQuery.isBlank()) "No VIP member passes synced" else "No results for \"$searchQuery\"",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Add VIP or monthly passes in your Client Portal (parking.devika77.com.np), then tap the Sync icon above.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(filteredMembers, key = { it.id }) { member ->
                        MemberCard(
                            member = member,
                            onPrintCard = {
                                val dateFormat = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
                                val siteTitle = when (val st = licenseService.getLicenseState()) {
                                    is PbLicenseService.LicenseState.ProActive -> st.customerName.ifBlank { "Smart Parking" }
                                    else -> "Smart Parking"
                                }
                                hardwareService.autoPrintMembershipPass(
                                    siteName = siteTitle,
                                    memberNo = member.memberNumber,
                                    memberName = member.fullName,
                                    phone = member.phone,
                                    vehicleNo = member.vehicleNumber,
                                    vehicleType = member.vehicleTypeId,
                                    planType = member.planType,
                                    validFrom = dateFormat.format(Date(member.startDate)),
                                    validUntil = dateFormat.format(Date(member.endDate)),
                                    amountPaid = member.feePaid,
                                    operatorName = "POS Operator"
                                ) {
                                    coroutineScope.launch(Dispatchers.Main) {
                                        Toast.makeText(context, "Membership Card Printed: ${member.fullName}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            onCall = if (member.phone.isNotBlank()) {
                                {
                                    val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${member.phone}"))
                                    context.startActivity(intent)
                                }
                            } else null
                        )
                    }
                    item { Spacer(modifier = Modifier.height(20.dp)) }
                }
            }
        }
    }
}

@Composable
fun MemberCard(
    member: MembershipEntity,
    onPrintCard: () -> Unit,
    onCall: (() -> Unit)?
) {
    val now = System.currentTimeMillis()
    val isExpired = member.endDate < now || !member.isActive
    val daysRemaining = if (!isExpired) {
        ((member.endDate - now) / (24 * 3600 * 1000L)).toInt().coerceAtLeast(0)
    } else 0

    val dateFormat = remember { SimpleDateFormat("dd MMM yyyy", Locale.getDefault()) }
    val isVip = member.planType.equals("VIP", ignoreCase = true) || member.planType.equals("VIP_PASS", ignoreCase = true)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isVip) PrimaryBlue.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header Row: Vehicle Plate + Status Badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = when (member.vehicleTypeId) {
                            "MOTORCYCLE" -> "🏍"
                            "VAN" -> "🚐"
                            "BUS" -> "🚌"
                            "TRUCK" -> "🚛"
                            else -> "🚗"
                        },
                        fontSize = 24.sp
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = member.vehicleNumber,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = member.fullName,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (isExpired) ErrorRed.copy(alpha = 0.15f) else SuccessGreen.copy(alpha = 0.15f)
                ) {
                    Text(
                        text = if (isExpired) "EXPIRED" else "${daysRemaining}d LEFT",
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        fontSize = 11.sp,
                        color = if (isExpired) ErrorRed else SuccessGreen,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // Details Rows (Clean Full-Width Key-Value Layout — zero clipping on narrow screens)
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = "Pass No", fontSize = 12.sp, color = TextSecondary)
                    Text(
                        text = member.memberNumber,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = "Plan", fontSize = 12.sp, color = TextSecondary)
                    Text(
                        text = member.planType.replace("_", " "),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isVip) PrimaryBlue else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = "Valid Until", fontSize = 12.sp, color = TextSecondary)
                    Text(
                        text = dateFormat.format(Date(member.endDate)),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
                if (member.phone.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(text = "Phone", fontSize = 12.sp, color = TextSecondary)
                        Text(
                            text = member.phone,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }

            // Action Row: Print Card ONLY (+ Call if phone entered)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onPrintCard,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue)
                ) {
                    Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("PRINT VIP CARD", fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }

                if (onCall != null) {
                    OutlinedIconButton(
                        onClick = onCall,
                        modifier = Modifier.size(44.dp),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.Phone, contentDescription = "Call Member", tint = SuccessGreen)
                    }
                }
            }
        }
    }
}

@Composable
fun MetricChip(
    modifier: Modifier = Modifier,
    title: String,
    value: String,
    color: Color
) {
    Card(
        modifier = modifier.height(76.dp),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.1f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = value,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = color,
                maxLines = 1
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = title,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
