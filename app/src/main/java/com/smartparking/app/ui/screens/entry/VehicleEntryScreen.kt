package com.smartparking.app.ui.screens.entry

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.smartparking.app.hardware.scanner.QrCaptureActivity
import com.smartparking.app.sync.ParkingSyncService
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.smartparking.app.data.local.SmartParkingDatabase
import com.smartparking.app.data.local.entity.MembershipEntity
import com.smartparking.app.data.local.entity.ParkingSessionEntity
import com.smartparking.app.domain.settings.PosSettingsRepository
import com.smartparking.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VehicleEntryScreen(
    navController: NavController,
    initialPlate: String = "",
    onGenerateTicket: (
        ticketNo: String,
        plateNumber: String,
        vehicleType: String,
        zone: String,
        customerPhone: String,
        entryTimeMillis: Long
    ) -> Unit = { _, _, _, _, _, _ -> }
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val database = remember { SmartParkingDatabase.getInstance(context) }
    val posSettingsRepo = remember { PosSettingsRepository.getInstance(context) }

    val enabledVehicleIds = remember { posSettingsRepo.getEnabledVehicleTypes() }
    val activeVehicleTypes = remember(enabledVehicleIds) {
        val all = listOf(
            VehicleTypeOption("CAR", "Car", "🚗"),
            VehicleTypeOption("MOTORCYCLE", "Bike", "🏍"),
            VehicleTypeOption("VAN", "Van", "🚐"),
            VehicleTypeOption("BUS", "Bus", "🚌"),
            VehicleTypeOption("TRUCK", "Truck", "🚚")
        )
        val filtered = all.filter { enabledVehicleIds.contains(it.id) }
        if (filtered.isEmpty()) all.take(2) else filtered
    }

    var plateNumber by remember { mutableStateOf(initialPlate.uppercase(Locale.US)) }
    var selectedVehicleType by remember {
        mutableStateOf(activeVehicleTypes.firstOrNull { it.id == "CAR" }?.id ?: activeVehicleTypes.first().id)
    }
    var selectedZone by remember { mutableStateOf("") }
    var customerPhone by remember { mutableStateOf("") }
    var isPrinting by remember { mutableStateOf(false) }

    // Real-time ticking clock for accurate entry timestamp display
    var currentTimeMillis by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            currentTimeMillis = System.currentTimeMillis()
            delay(1000L)
        }
    }
    val liveClockText = remember(currentTimeMillis) {
        SimpleDateFormat("dd MMM yyyy • hh:mm:ss a", Locale.getDefault()).format(Date(currentTimeMillis))
    }

    // Toggle between Numeric Keypad (default) and Full Character Keyboard
    var isNumericKeyboard by remember { mutableStateOf(true) }

    var matchedMember by remember { mutableStateOf<MembershipEntity?>(null) }

    // Instant Camera QR Scanner for VIP Member Card on Entry
    val vipQrLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val raw = result.contents?.trim()
        if (!raw.isNullOrBlank()) {
            val cleanCode = raw
                .removePrefix("MEMBER:")
                .removePrefix("member:")
                .removePrefix("PASS:")
                .removePrefix("pass:")
                .trim()
                .uppercase(Locale.US)
            coroutineScope.launch {
                val member = withContext(Dispatchers.IO) {
                    database.membershipDao().getMembershipByNumber(cleanCode)
                        ?: database.membershipDao().getActiveMembershipForVehicle(cleanCode)
                }
                if (member != null) {
                    val nowMs = System.currentTimeMillis()
                    if (!member.isActive || member.endDate < nowMs) {
                        val df = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
                        Toast.makeText(
                            context,
                            "VIP Pass expired on ${df.format(Date(member.endDate))} — Standard entry applies.",
                            Toast.LENGTH_LONG
                        ).show()
                        plateNumber = member.vehicleNumber.uppercase(Locale.US)
                    } else {
                        plateNumber = member.vehicleNumber.uppercase(Locale.US)
                        selectedVehicleType = member.vehicleTypeId
                        if (member.phone.isNotBlank()) customerPhone = member.phone
                        matchedMember = member
                        Toast.makeText(context, "VIP Member Loaded: ${member.fullName}", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(context, "No VIP member pass found for \"$cleanCode\"", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun startVipCardScanner() {
        val options = ScanOptions().apply {
            setCaptureActivity(QrCaptureActivity::class.java)
            setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES)
            setPrompt("Scan VIP Member Card QR")
            setCameraId(0)
            setBeepEnabled(true)
            setBarcodeImageEnabled(false)
            setOrientationLocked(true)
        }
        vipQrLauncher.launch(options)
    }

    val vipCameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startVipCardScanner()
        else Toast.makeText(context, "Camera permission required to scan VIP cards.", Toast.LENGTH_SHORT).show()
    }

    fun launchVipCardScan() {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (granted) startVipCardScanner() else vipCameraPermLauncher.launch(Manifest.permission.CAMERA)
    }

    // Auto-focus and auto-show numeric keyboard
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        delay(220)
        try {
            focusRequester.requestFocus()
            keyboardController?.show()
        } catch (_: Exception) {}
    }

    LaunchedEffect(activeVehicleTypes) {
        if (activeVehicleTypes.none { it.id == selectedVehicleType }) {
            selectedVehicleType = activeVehicleTypes.first().id
        }
    }

    // Real-time lookup for active VIP membership
    LaunchedEffect(plateNumber) {
        val cleanPlate = plateNumber.trim().uppercase(Locale.US)
        if (cleanPlate.length >= 3) {
            withContext(Dispatchers.IO) {
                val member = database.membershipDao().getActiveMembershipForVehicle(cleanPlate)
                withContext(Dispatchers.Main) {
                    matchedMember = member
                    member?.let {
                        selectedVehicleType = it.vehicleTypeId
                        if (it.phone.isNotBlank() && customerPhone.isBlank()) {
                            customerPhone = it.phone
                        }
                    }
                }
            }
        } else {
            matchedMember = null
        }
    }

    fun submitEntry() {
        if (plateNumber.isNotBlank() && !isPrinting) {
            isPrinting = true
            val cleanPlate = plateNumber.trim().uppercase(Locale.US)
            val nowEpoch = System.currentTimeMillis()
            // Deterministic real-time ticket ID (zero randomness)
            val ticketNo = "SP-" + SimpleDateFormat("yyMMdd-HHmmss", Locale.US).format(Date(nowEpoch))

            coroutineScope.launch {
                withContext(Dispatchers.IO) {
                    val session = ParkingSessionEntity(
                        id = UUID.randomUUID().toString(),
                        ticketNumber = ticketNo,
                        siteId = "site_default_01",
                        zoneId = selectedZone.ifBlank { null },
                        vehicleNumber = cleanPlate,
                        vehicleTypeId = selectedVehicleType,
                        customerPhone = customerPhone.trim().ifBlank { null },
                        entryTime = nowEpoch,
                        status = "PARKED",
                        notes = matchedMember?.let { "Member Pass: ${it.memberNumber} (${it.fullName})" }
                    )
                    database.parkingSessionDao().insertSession(session)
                }

                // Trigger instant background cloud sync so Client Portal Reports update in real time
                coroutineScope.launch(Dispatchers.IO) {
                    try { ParkingSyncService.getInstance(context).syncWithCloud() } catch (_: Exception) {}
                }

                // Print exact DB ticketNo & exact real-time entryTimeMillis so QR matches DB 100%
                onGenerateTicket(ticketNo, cleanPlate, selectedVehicleType, selectedZone, customerPhone.trim(), nowEpoch)

                withContext(Dispatchers.Main) {
                    isPrinting = false
                    Toast.makeText(context, "Entry Recorded: $ticketNo", Toast.LENGTH_SHORT).show()
                    navController.popBackStack()
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Vehicle Entry",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Record entry & print QR slip",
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
                .padding(horizontal = 14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Spacer(modifier = Modifier.height(2.dp))

            // 0. Real-Time Live Entry Clock Strip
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
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.AccessTime,
                            contentDescription = null,
                            tint = PrimaryBlue,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "LIVE ENTRY TIME",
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

            // 1. Vehicle License Plate Input Card (Auto Numeric Keypad + Clean 1-Tap Switcher)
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
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "License Plate *",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = SuccessGreen.copy(alpha = 0.14f),
                                modifier = Modifier.clickable { launchVipCardScan() }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.QrCodeScanner,
                                        contentDescription = "Scan VIP Card",
                                        tint = SuccessGreen,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "VIP",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SuccessGreen,
                                        maxLines = 1
                                    )
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = PrimaryBlue.copy(alpha = 0.14f),
                                modifier = Modifier.clickable {
                                    isNumericKeyboard = !isNumericKeyboard
                                    keyboardController?.show()
                                }
                            ) {
                                Text(
                                    text = if (isNumericKeyboard) "🔢 123" else "🔤 ABC",
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = PrimaryBlue,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = plateNumber,
                        onValueChange = { plateNumber = it.uppercase() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester),
                        placeholder = {
                            Text(
                                text = "Enter vehicle number",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        textStyle = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp
                        ),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        leadingIcon = {
                            Icon(Icons.Default.DirectionsCar, contentDescription = null, tint = PrimaryBlue)
                        },
                        trailingIcon = {
                            if (plateNumber.isNotEmpty()) {
                                IconButton(onClick = { plateNumber = "" }) {
                                    Icon(Icons.Default.Clear, contentDescription = "Clear", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            keyboardType = if (isNumericKeyboard) KeyboardType.Number else KeyboardType.Text,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                keyboardController?.hide()
                                submitEntry()
                            }
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = PrimaryBlue,
                            unfocusedBorderColor = BorderLight
                        )
                    )
                }
            }

            // 2. VIP Membership Found Banner
            matchedMember?.let { member ->
                val dateFormat = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = PrimaryBlue.copy(alpha = 0.12f),
                    border = CardDefaults.outlinedCardBorder()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = PrimaryBlue,
                            modifier = Modifier.size(38.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Star, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "VIP MEMBER PASS",
                                    fontSize = 11.sp,
                                    color = PrimaryBlue,
                                    fontWeight = FontWeight.Bold
                                )
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = SuccessGreen
                                ) {
                                    Text(
                                        text = "FREE EXIT",
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                        fontSize = 10.sp,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Text(
                                text = "${member.fullName} (${member.memberNumber})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Valid until ${dateFormat.format(Date(member.endDate))}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            // 3. Vehicle Type Selector (Uniform Equal Boxes)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Vehicle Type",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )

                val chunkedVehicles = remember(activeVehicleTypes) {
                    if (activeVehicleTypes.size <= 4) listOf(activeVehicleTypes) else activeVehicleTypes.chunked(3)
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    chunkedVehicles.forEach { rowTypes ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowTypes.forEach { type ->
                                VehicleTypeCard(
                                    modifier = Modifier.weight(1f),
                                    type = type,
                                    isSelected = selectedVehicleType == type.id,
                                    onSelect = { selectedVehicleType = type.id }
                                )
                            }
                        }
                    }
                }
            }

            // 4. Parking Zone Picker (Optional — tap again to clear; only shown if selected)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Parking Zone (Optional)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    zones.forEach { zone ->
                        ZoneChip(
                            label = zone,
                            isSelected = selectedZone == zone,
                            onSelect = { selectedZone = if (selectedZone == zone) "" else zone },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // 5. Customer Phone (Optional) - Aligned Matching Box
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Customer Phone (Optional)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )

                OutlinedTextField(
                    value = customerPhone,
                    onValueChange = { customerPhone = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("98XXXXXXXX", maxLines = 1) },
                    leadingIcon = {
                        Icon(Icons.Default.Phone, contentDescription = null, tint = PrimaryBlue)
                    },
                    trailingIcon = {
                        if (customerPhone.isNotEmpty()) {
                            IconButton(onClick = { customerPhone = "" }) {
                                Icon(Icons.Default.Clear, contentDescription = "Clear", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = PrimaryBlue,
                        unfocusedBorderColor = BorderLight
                    )
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            // 6. Generate & Auto Print Button
            Button(
                onClick = { submitEntry() },
                enabled = plateNumber.isNotBlank() && !isPrinting,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue)
            ) {
                if (isPrinting) {
                    CircularProgressIndicator(color = Color.White, modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(text = "🖨️", fontSize = 20.sp)
                        Text(
                            text = if (matchedMember != null) "PRINT VIP PASS ENTRY" else "GENERATE & PRINT TICKET",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@Composable
fun VehicleTypeCard(
    modifier: Modifier = Modifier,
    type: VehicleTypeOption,
    isSelected: Boolean,
    onSelect: () -> Unit
) {
    Card(
        modifier = modifier
            .height(80.dp)
            .clickable { onSelect() },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) PrimaryBlue else MaterialTheme.colorScheme.surface
        ),
        border = if (isSelected) null else CardDefaults.outlinedCardBorder()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(text = type.icon, fontSize = 24.sp)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = type.label,
                fontSize = 12.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun ZoneChip(
    label: String,
    isSelected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .height(48.dp)
            .clickable { onSelect() },
        shape = RoundedCornerShape(12.dp),
        color = if (isSelected) PrimaryBlue.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant,
        border = if (isSelected) ButtonDefaults.outlinedButtonBorder else null
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                color = if (isSelected) PrimaryBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

data class VehicleTypeOption(
    val id: String,
    val label: String,
    val icon: String
)

val vehicleTypes = listOf(
    VehicleTypeOption("CAR", "Car", "🚗"),
    VehicleTypeOption("MOTORCYCLE", "Bike", "🏍"),
    VehicleTypeOption("VAN", "Van", "🚐"),
    VehicleTypeOption("BUS", "Bus", "🚌")
)

val zones = listOf(
    "Ground - A",
    "Basement - B",
    "VIP Zone"
)
