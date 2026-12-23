@file:OptIn(ExperimentalMaterial3Api::class)

package com.smartparking.app.ui.screens.dashboard

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.smartparking.app.data.local.SmartParkingDatabase
import com.smartparking.app.data.local.entity.ParkingSessionEntity
import com.smartparking.app.hardware.capability.DeviceCapabilities
import com.smartparking.app.hardware.sunmi.SunmiScannerReceiver
import com.smartparking.app.license.PbLicenseService
import com.smartparking.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun DashboardScreen(
    navController: NavController,
    capabilities: DeviceCapabilities? = null
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val database = remember { SmartParkingDatabase.getInstance(context) }
    val licenseService = remember { PbLicenseService.getInstance(context) }

    var licenseState by remember { mutableStateOf(licenseService.getLicenseState()) }
    var isSyncing by remember { mutableStateOf(false) }

    // Real-time ticking clock (updates every second for live clock + parked durations)
    var currentTimeMillis by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            currentTimeMillis = System.currentTimeMillis()
            delay(1000L)
        }
    }
    val liveClockText = remember(currentTimeMillis) {
        SimpleDateFormat("dd MMM • hh:mm:ss a", Locale.getDefault()).format(Date(currentTimeMillis))
    }

    // Start of current day timestamp for shift metrics
    val startOfDay = remember {
        Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    // Live Room DB flows
    val parkedCount by database.parkingSessionDao().getCurrentlyParkedCountFlow().collectAsState(initial = 0)
    val todayEntries by database.parkingSessionDao().getTodayEntriesCountFlow(startOfDay).collectAsState(initial = 0)
    val todayExits by database.parkingSessionDao().getTodayExitsCountFlow(startOfDay).collectAsState(initial = 0)
    val liveParkedSessions by database.parkingSessionDao().getParkedSessionsFlow().collectAsState(initial = emptyList())

    val totalCapacity = 200
    val availableSpots = (totalCapacity - parkedCount).coerceAtLeast(0)

    // Background sync on launch
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            com.smartparking.app.sync.ParkingSyncService.getInstance(context).syncWithCloud()
        }
        licenseState = licenseService.getLicenseState()
    }

    // Auto-navigate to exit when hardware barcode/QR is scanned anywhere from the dashboard
    LaunchedEffect(Unit) {
        SunmiScannerReceiver.scanFlow.collect { result ->
            if (result.data.isNotBlank()) {
                withContext(Dispatchers.Main) {
                    navController.navigate("exit?ticketNo=${result.data}")
                }
            }
        }
    }

    Scaffold(
        topBar = {
            DashboardTopBar(
                capabilities = capabilities,
                licenseState = licenseState,
                isSyncing = isSyncing,
                onQuickScanClick = { navController.navigate("exit?autoScan=true") },
                onLicenseClick = { navController.navigate("license") },
                onMembershipClick = { navController.navigate("membership") },
                onReportsClick = { navController.navigate("reports") },
                onInfoClick = { navController.navigate("device_info") },
                onSyncClick = {
                    if (!isSyncing) {
                        isSyncing = true
                        coroutineScope.launch {
                            val res = withContext(Dispatchers.IO) {
                                com.smartparking.app.sync.ParkingSyncService.getInstance(context).syncWithCloud()
                            }
                            isSyncing = false
                            licenseState = licenseService.getLicenseState()
                            Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item { Spacer(modifier = Modifier.height(2.dp)) }

            // 0. LIVE REAL-TIME TERMINAL CLOCK STRIP
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AccessTime,
                                contentDescription = null,
                                tint = PrimaryBlue,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "LIVE TIME",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryBlue
                            )
                        }
                        Text(
                            text = liveClockText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1
                        )
                    }
                }
            }

            // 1. PRIMARY OPERATIONAL ACTIONS (Vehicle Entry & Vehicle Exit)
            item {
                HeroActionsSection(
                    onEntryClick = { navController.navigate("entry") },
                    onExitClick = { navController.navigate("exit") }
                )
            }

            // 2. PARKING OCCUPANCY & CAPACITY CARD
            item {
                OccupancyCard(
                    total = totalCapacity,
                    occupied = parkedCount,
                    available = availableSpots
                )
            }

            // 3. TODAY'S SHIFT METRICS (3 Perfectly Aligned Equal-Height Tiles)
            item {
                ShiftMetricsRow(
                    parkedCount = parkedCount,
                    todayEntries = todayEntries,
                    todayExits = todayExits
                )
            }

            // 4. CURRENTLY PARKED VEHICLES HEADER
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Parked Vehicles (${liveParkedSessions.size})",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Tap any vehicle to bill & exit",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    TextButton(
                        onClick = { navController.navigate("reports") },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("All Logs", fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
                    }
                }
            }

            // 5. PARKED VEHICLES LIST
            if (liveParkedSessions.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(text = "🅿️", fontSize = 32.sp)
                            Text(
                                text = "Parking Lot is Empty",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Tap \"Vehicle Entry\" to record incoming vehicle and print QR slip.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(liveParkedSessions.take(15), key = { it.id }) { session ->
                    LiveParkedVehicleItem(
                        session = session,
                        nowMillis = currentTimeMillis,
                        onExitClick = {
                            navController.navigate("exit?ticketNo=${session.ticketNumber}")
                        }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(20.dp)) }
        }
    }
}

@Composable
fun DashboardTopBar(
    capabilities: DeviceCapabilities?,
    licenseState: PbLicenseService.LicenseState,
    isSyncing: Boolean,
    onQuickScanClick: () -> Unit,
    onLicenseClick: () -> Unit,
    onMembershipClick: () -> Unit,
    onReportsClick: () -> Unit,
    onInfoClick: () -> Unit,
    onSyncClick: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    TopAppBar(
        title = {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Smart Parking",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(SuccessGreen, CircleShape)
                    )
                }
                Text(
                    text = capabilities?.let { "${it.manufacturer} ${it.model}" } ?: "SUNMI POS",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        actions = {
            // Instant Camera QR Scan Button right in Top Bar
            IconButton(onClick = onQuickScanClick) {
                Icon(
                    imageVector = Icons.Default.QrCodeScanner,
                    contentDescription = "Scan Ticket QR",
                    tint = PrimaryBlue
                )
            }

            // Compact License Status Pill
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onLicenseClick() },
                color = when (licenseState) {
                    is PbLicenseService.LicenseState.ProActive -> SuccessGreen.copy(alpha = 0.15f)
                    is PbLicenseService.LicenseState.TrialActive -> PrimaryBlue.copy(alpha = 0.15f)
                    is PbLicenseService.LicenseState.Expired -> ErrorRed.copy(alpha = 0.15f)
                }
            ) {
                Text(
                    text = when (licenseState) {
                        is PbLicenseService.LicenseState.ProActive -> "👑 PRO"
                        is PbLicenseService.LicenseState.TrialActive -> "⏳ ${licenseState.daysRemaining}d"
                        is PbLicenseService.LicenseState.Expired -> "🔴 Exp"
                    },
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    color = when (licenseState) {
                        is PbLicenseService.LicenseState.ProActive -> SuccessGreen
                        is PbLicenseService.LicenseState.TrialActive -> PrimaryBlue
                        is PbLicenseService.LicenseState.Expired -> ErrorRed
                    }
                )
            }

            // Secondary Tools Menu
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "Menu",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }

                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    modifier = Modifier.width(225.dp)
                ) {
                    DropdownMenuItem(
                        text = { Text("VIP Memberships", fontWeight = FontWeight.SemiBold) },
                        leadingIcon = { Text("👑", fontSize = 17.sp) },
                        onClick = {
                            menuExpanded = false
                            onMembershipClick()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Reports & History", fontWeight = FontWeight.SemiBold) },
                        leadingIcon = { Text("📊", fontSize = 17.sp) },
                        onClick = {
                            menuExpanded = false
                            onReportsClick()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("PB License & Trial", fontWeight = FontWeight.SemiBold) },
                        leadingIcon = { Text("🔑", fontSize = 17.sp) },
                        onClick = {
                            menuExpanded = false
                            onLicenseClick()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Terminal Diagnostics", fontWeight = FontWeight.SemiBold) },
                        leadingIcon = { Text("⚙️", fontSize = 17.sp) },
                        onClick = {
                            menuExpanded = false
                            onInfoClick()
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("Sync with Cloud", fontWeight = FontWeight.SemiBold)
                                if (isSyncing) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                }
                            }
                        },
                        leadingIcon = { Text("🔄", fontSize = 17.sp) },
                        onClick = {
                            menuExpanded = false
                            onSyncClick()
                        }
                    )
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    )
}

@Composable
fun HeroActionsSection(
    onEntryClick: () -> Unit,
    onExitClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // VEHICLE ENTRY HERO CARD
        Card(
            modifier = Modifier
                .weight(1f)
                .height(116.dp)
                .clickable { onEntryClick() },
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = PrimaryBlue),
            elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "🚗", fontSize = 26.sp)
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color.White.copy(alpha = 0.22f)
                    ) {
                        Text(
                            text = "IN",
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1
                        )
                    }
                }

                Column {
                    Text(
                        text = "Vehicle Entry",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Print QR Ticket",
                        fontSize = 11.sp,
                        color = Color.White.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // VEHICLE EXIT HERO CARD
        Card(
            modifier = Modifier
                .weight(1f)
                .height(116.dp)
                .clickable { onExitClick() },
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = SuccessGreen),
            elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "🚪", fontSize = 26.sp)
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color.White.copy(alpha = 0.22f)
                    ) {
                        Text(
                            text = "OUT",
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1
                        )
                    }
                }

                Column {
                    Text(
                        text = "Vehicle Exit",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Scan QR & Bill",
                        fontSize = 11.sp,
                        color = Color.White.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun OccupancyCard(
    total: Int,
    occupied: Int,
    available: Int
) {
    val percentage = if (total > 0) (occupied.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
    val isNearCapacity = percentage >= 0.85f

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Parking Availability",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "$available",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isNearCapacity) AmberWarning else SuccessGreen
                        )
                        Text(
                            text = "free / $total total",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isNearCapacity) ErrorRed.copy(alpha = 0.15f) else SuccessGreen.copy(alpha = 0.15f)
                ) {
                    Text(
                        text = "${(percentage * 100).toInt()}% FULL",
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isNearCapacity) ErrorRed else SuccessGreen,
                        maxLines = 1
                    )
                }
            }

            LinearProgressIndicator(
                progress = { percentage },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp)),
                color = if (isNearCapacity) ErrorRed else PrimaryBlue,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Occupied: $occupied",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Available: $available",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = SuccessGreen
                )
            }
        }
    }
}

@Composable
fun ShiftMetricsRow(
    parkedCount: Int,
    todayEntries: Int,
    todayExits: Int
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ShiftMetricTile(
            modifier = Modifier.weight(1f),
            title = "Parked",
            value = "$parkedCount",
            icon = "🚗",
            color = StatusParked
        )
        ShiftMetricTile(
            modifier = Modifier.weight(1f),
            title = "Today In",
            value = "$todayEntries",
            icon = "📥",
            color = PrimaryBlue
        )
        ShiftMetricTile(
            modifier = Modifier.weight(1f),
            title = "Today Out",
            value = "$todayExits",
            icon = "📤",
            color = SuccessGreen
        )
    }
}

@Composable
fun ShiftMetricTile(
    modifier: Modifier = Modifier,
    title: String,
    value: String,
    icon: String,
    color: Color
) {
    Card(
        modifier = modifier.height(86.dp),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(text = icon, fontSize = 14.sp)
                Text(
                    text = title,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = value,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = color,
                maxLines = 1
            )
        }
    }
}

@Composable
fun LiveParkedVehicleItem(
    session: ParkingSessionEntity,
    nowMillis: Long,
    onExitClick: () -> Unit
) {
    val timeFormat = remember { SimpleDateFormat("hh:mm a", Locale.getDefault()) }
    val elapsedMinutes = ((nowMillis - session.entryTime) / 60000L).coerceAtLeast(0L)
    val elapsedFormatted = if (elapsedMinutes < 60) "${elapsedMinutes}m" else "${elapsedMinutes / 60}h ${elapsedMinutes % 60}m"

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onExitClick() },
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = PrimaryBlue.copy(alpha = 0.12f),
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = when (session.vehicleTypeId) {
                                "MOTORCYCLE" -> "🏍"
                                "VAN" -> "🚐"
                                "BUS" -> "🚌"
                                "TRUCK" -> "🚚"
                                else -> "🚗"
                            },
                            fontSize = 20.sp
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = session.vehicleNumber,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = "In ${timeFormat.format(Date(session.entryTime))}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                        Text(text = "•", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = elapsedFormatted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = PrimaryBlue,
                            maxLines = 1
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Button(
                onClick = onExitClick,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = SuccessGreen),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.height(36.dp)
            ) {
                Text("EXIT", fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
    }
}
