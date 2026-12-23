package com.smartparking.app.ui.screens.exit

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.navigation.NavController
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.smartparking.app.data.local.SmartParkingDatabase
import com.smartparking.app.data.local.entity.MembershipEntity
import com.smartparking.app.domain.settings.PosSettingsRepository
import com.smartparking.app.domain.tariff.TariffEngine
import com.smartparking.app.domain.tariff.TariffRepository
import com.smartparking.app.hardware.scanner.QrCaptureActivity
import com.smartparking.app.hardware.sunmi.SunmiScannerReceiver
import com.smartparking.app.sync.ParkingSyncService
import com.smartparking.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ExitVehicleInfo(
    val sessionId: String,
    val ticketNumber: String,
    val vehicleNumber: String,
    val vehicleType: String,
    val entryTimeMillis: Long,
    val exitTimeMillis: Long,
    val entryTime: String,
    val exitTime: String,
    val entryTimeFull: String,
    val exitTimeFull: String,
    val duration: String,
    val durationMinutes: Long,
    val parkingFee: String,
    val discount: String,
    val totalPaid: String,
    val zoneName: String? = null,
    val customerPhone: String? = null,
    val membership: MembershipEntity? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VehicleExitScreen(
    navController: NavController,
    initialTicketNumber: String = "",
    autoLaunchScanner: Boolean = false,
    onProcessExit: (vehicleInfo: ExitVehicleInfo, paymentMethod: String) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val database = remember { SmartParkingDatabase.getInstance(context) }
    val tariffEngine = remember { TariffEngine() }
    val posSettingsRepo = remember { PosSettingsRepository.getInstance(context) }
    val keyboardController = LocalSoftwareKeyboardController.current

    val enabledPaymentMethods = remember { posSettingsRepo.getEnabledPaymentMethods() }

    var searchQuery by remember { mutableStateOf(initialTicketNumber) }
    var vehicleFound by remember { mutableStateOf<ExitVehicleInfo?>(null) }
    var selectedPayment by remember {
        mutableStateOf(enabledPaymentMethods.firstOrNull { it != "VIP_PASS" } ?: "CASH")
    }
    var isSearching by remember { mutableStateOf(false) }
    var isCompleting by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }

    // Real-time ticking clock (updates every second)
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

    fun buildExitInfo(
        sessionId: String,
        ticketNumber: String,
        vehicleNumber: String,
        vehicleType: String,
        entryTimeMillis: Long,
        exitTimeMillis: Long,
        zoneName: String?,
        customerPhone: String?,
        activeMember: MembershipEntity?
    ): ExitVehicleInfo {
        val durationMinutes = tariffEngine.calculateDuration(entryTimeMillis, exitTimeMillis)
        val durationFormatted = tariffEngine.formatDuration(durationMinutes)

        val shortFmt = SimpleDateFormat("hh:mm:ss a", Locale.getDefault())
        val fullFmt = SimpleDateFormat("dd MMM yyyy hh:mm:ss a", Locale.getDefault())
        val activeTariff = TariffRepository.getInstance(context).getTariff(vehicleType)

        val calcResult = tariffEngine.calculateFee(
            durationMinutes = durationMinutes,
            tariffConfig = activeTariff,
            isLostTicket = false,
            memberDiscountPercent = activeMember?.discountPercent,
            memberInfo = activeMember?.let { "${it.planType} Pass" }
        )

        return ExitVehicleInfo(
            sessionId = sessionId,
            ticketNumber = ticketNumber,
            vehicleNumber = vehicleNumber,
            vehicleType = vehicleType,
            entryTimeMillis = entryTimeMillis,
            exitTimeMillis = exitTimeMillis,
            entryTime = shortFmt.format(Date(entryTimeMillis)),
            exitTime = shortFmt.format(Date(exitTimeMillis)),
            entryTimeFull = fullFmt.format(Date(entryTimeMillis)),
            exitTimeFull = fullFmt.format(Date(exitTimeMillis)),
            duration = durationFormatted,
            durationMinutes = durationMinutes,
            parkingFee = calcResult.grossAmount.toPlainString(),
            discount = calcResult.discountAmount.toPlainString(),
            totalPaid = calcResult.netAmount.toPlainString(),
            zoneName = zoneName?.takeIf { it.isNotBlank() },
            customerPhone = customerPhone?.takeIf { it.isNotBlank() },
            membership = activeMember
        )
    }

    fun lookupVehicle(queryStr: String) {
        // Strip QR payload prefix like "TICKET:", "PASS:", or "MEMBER:" automatically
        val clean = queryStr.trim()
            .removePrefix("TICKET:")
            .removePrefix("ticket:")
            .removePrefix("PASS:")
            .removePrefix("pass:")
            .removePrefix("MEMBER:")
            .removePrefix("member:")
            .trim()
            .uppercase(Locale.US)
        if (clean.isBlank()) return
        isSearching = true
        searchError = null
        keyboardController?.hide()

        coroutineScope.launch {
            withContext(Dispatchers.IO) {
                var session = database.parkingSessionDao().getSessionByTicketNumber(clean)
                if (session == null || session.status != "PARKED") {
                    session = database.parkingSessionDao().getActiveSessionByVehicleNumber(clean)
                }
                if (session == null) {
                    val searchResults = database.parkingSessionDao().searchSessions(clean)
                    session = searchResults.firstOrNull { it.status == "PARKED" }
                }

                // Smart VIP Member Card QR detection: if scanned code is a VIP Member Pass No
                if (session == null) {
                    val scannedMember = database.membershipDao().getMembershipByNumber(clean)
                    if (scannedMember != null) {
                        val nowMs = System.currentTimeMillis()
                        val isMemberValid = scannedMember.isActive && scannedMember.endDate >= nowMs
                        val memberSession = database.parkingSessionDao().getActiveSessionByVehicleNumber(scannedMember.vehicleNumber)

                        if (memberSession != null) {
                            // VIP Member is currently PARKED -> proceed straight to Exit billing!
                            session = memberSession
                        } else if (isMemberValid) {
                            // Valid VIP Member is NOT parked -> route directly to Entry pre-filled!
                            withContext(Dispatchers.Main) {
                                isSearching = false
                                Toast.makeText(
                                    context,
                                    "VIP Pass Valid (${scannedMember.fullName}) — Opening Vehicle Entry",
                                    Toast.LENGTH_SHORT
                                ).show()
                                navController.navigate("entry?plate=${android.net.Uri.encode(scannedMember.vehicleNumber)}") {
                                    popUpTo("dashboard") { inclusive = false }
                                }
                            }
                            return@withContext
                        } else {
                            val df = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
                            withContext(Dispatchers.Main) {
                                isSearching = false
                                searchError = "VIP Pass (${scannedMember.fullName}) expired on ${df.format(Date(scannedMember.endDate))}. Regular parking fee applies."
                            }
                            return@withContext
                        }
                    }
                }

                if (session != null) {
                    val exitTimeEpoch = System.currentTimeMillis()
                    val activeMember = database.membershipDao().getActiveMembershipForVehicle(session.vehicleNumber, exitTimeEpoch)
                    val info = buildExitInfo(
                        sessionId = session.id,
                        ticketNumber = session.ticketNumber,
                        vehicleNumber = session.vehicleNumber,
                        vehicleType = session.vehicleTypeId,
                        entryTimeMillis = session.entryTime,
                        exitTimeMillis = exitTimeEpoch,
                        zoneName = session.zoneId,
                        customerPhone = session.customerPhone,
                        activeMember = activeMember
                    )
                    withContext(Dispatchers.Main) {
                        isSearching = false
                        vehicleFound = info
                        if (activeMember != null) {
                            selectedPayment = "VIP_PASS"
                        }
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        isSearching = false
                        searchError = "No parked vehicle found matching \"$clean\"."
                    }
                }
            }
        }
    }

    // Keep Exit Time, Duration & Parking Fee ticking in REAL TIME while checkout is open
    LaunchedEffect(vehicleFound?.sessionId, currentTimeMillis) {
        val current = vehicleFound ?: return@LaunchedEffect
        vehicleFound = buildExitInfo(
            sessionId = current.sessionId,
            ticketNumber = current.ticketNumber,
            vehicleNumber = current.vehicleNumber,
            vehicleType = current.vehicleType,
            entryTimeMillis = current.entryTimeMillis,
            exitTimeMillis = currentTimeMillis,
            zoneName = current.zoneName,
            customerPhone = current.customerPhone,
            activeMember = current.membership
        )
    }

    // Instant Portrait Camera QR/Barcode Scanner Launcher (100% Offline - Works on SUNMI V2/V2s/V3)
    val qrScanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val scanned = result.contents?.trim()
        if (!scanned.isNullOrBlank()) {
            searchQuery = scanned.uppercase(Locale.US)
            lookupVehicle(scanned)
        }
    }

    fun startCameraScanner() {
        val options = ScanOptions().apply {
            setCaptureActivity(QrCaptureActivity::class.java)
            setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES)
            setPrompt("Scan Parking Ticket QR or Barcode")
            setCameraId(0) // Rear camera
            setBeepEnabled(true)
            setBarcodeImageEnabled(false)
            setOrientationLocked(true)
        }
        qrScanLauncher.launch(options)
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startCameraScanner()
        } else {
            Toast.makeText(context, "Camera permission is required to scan ticket QR codes.", Toast.LENGTH_LONG).show()
        }
    }

    fun launchCameraQrScan() {
        val hasCameraPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        if (hasCameraPerm) {
            startCameraScanner()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // 1. Reactive subscription to SUNMI physical side-button scanner broadcasts (works alongside camera)
    LaunchedEffect(Unit) {
        SunmiScannerReceiver.scanFlow.collect { result ->
            if (result.data.isNotBlank()) {
                searchQuery = result.data.uppercase(Locale.US)
                lookupVehicle(result.data)
            }
        }
    }

    // 2. Auto-load initial ticket OR auto-open camera scanner if navigated via quick scan button
    LaunchedEffect(initialTicketNumber, autoLaunchScanner) {
        if (initialTicketNumber.isNotBlank()) {
            searchQuery = initialTicketNumber
            lookupVehicle(initialTicketNumber)
        } else if (autoLaunchScanner) {
            delay(150)
            launchCameraQrScan()
        }
    }

    LaunchedEffect(enabledPaymentMethods, vehicleFound) {
        if (vehicleFound?.membership != null) {
            selectedPayment = "VIP_PASS"
        } else if (!enabledPaymentMethods.contains(selectedPayment)) {
            selectedPayment = enabledPaymentMethods.firstOrNull { it != "VIP_PASS" } ?: "CASH"
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Vehicle Exit & Billing",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Scan ticket QR or search plate",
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

            // 0. Real-Time Live Exit Clock Strip
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = SuccessGreen.copy(alpha = 0.08f)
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
                            tint = SuccessGreen,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "LIVE EXIT TIME",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = SuccessGreen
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

            if (vehicleFound == null) {
                // 1. Instant Camera QR Scanner Card
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { launchCameraQrScan() },
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = PrimaryBlue),
                    elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 22.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color.White.copy(alpha = 0.18f),
                            modifier = Modifier.size(60.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.QrCodeScanner,
                                    contentDescription = "Scan QR",
                                    modifier = Modifier.size(34.dp),
                                    tint = Color.White
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Tap to Scan Ticket QR Code",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CameraAlt,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Opens instant camera scanner • Side laser also active",
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.85f),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                // 2. Manual Search Box — Pixel-Perfect Height Alignment (56.dp input + 56.dp button)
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
                        Text(
                            text = "Or Search by Plate / Ticket Number",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it.uppercase() },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 54.dp),
                                placeholder = {
                                    Text(
                                        text = "Plate or Ticket No",
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingIcon = {
                                    Icon(Icons.Default.Search, contentDescription = null, tint = PrimaryBlue)
                                },
                                trailingIcon = {
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            Icon(Icons.Default.Clear, contentDescription = "Clear", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Characters,
                                    imeAction = ImeAction.Search
                                ),
                                keyboardActions = KeyboardActions(
                                    onSearch = { lookupVehicle(searchQuery) }
                                ),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = PrimaryBlue,
                                    unfocusedBorderColor = BorderLight
                                )
                            )

                            Button(
                                onClick = { lookupVehicle(searchQuery) },
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .widthIn(min = 78.dp),
                                shape = RoundedCornerShape(12.dp),
                                enabled = searchQuery.isNotBlank() && !isSearching,
                                colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue),
                                contentPadding = PaddingValues(horizontal = 14.dp)
                            ) {
                                if (isSearching) {
                                    CircularProgressIndicator(color = Color.White, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                } else {
                                    Text("FIND", fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
                                }
                            }
                        }

                        searchError?.let { err ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = ErrorRed.copy(alpha = 0.12f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = err,
                                    modifier = Modifier.padding(10.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ErrorRed,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            } else {
                // Vehicle Found Display
                val vehicle = vehicleFound!!

                // VIP Member Pass Highlight
                vehicle.membership?.let { member ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = SuccessGreen.copy(alpha = 0.12f),
                        border = CardDefaults.outlinedCardBorder()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Default.Star, contentDescription = null, tint = SuccessGreen)
                            Column {
                                Text(
                                    text = "VIP MEMBER PASS APPLIED",
                                    fontSize = 11.sp,
                                    color = SuccessGreen,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${member.fullName} - ${member.planType.replace("_", " ")}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "100% Free Parking Exit Waived",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SuccessGreen
                                )
                            }
                        }
                    }
                }

                // Vehicle Details Card (Real-time ticking Exit Time & Duration)
                VehicleExitDetailsCard(vehicle = vehicle)

                // Payment Method Selector (Uniform Equal Boxes)
                PaymentMethodSection(
                    selectedMethod = selectedPayment,
                    isMemberPass = vehicle.membership != null,
                    enabledMethods = enabledPaymentMethods,
                    onMethodSelected = { selectedPayment = it }
                )

                // QR Display Card (Shown when QR / Online Payment is selected)
                if (selectedPayment == "QR_ONLINE") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        ),
                        shape = RoundedCornerShape(16.dp),
                        border = CardDefaults.outlinedCardBorder()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "📱 Scan to Pay NPR ${vehicle.totalPaid}",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )

                            val qrBitmap = remember { posSettingsRepo.getQrBitmap() }
                            if (qrBitmap != null) {
                                Image(
                                    bitmap = qrBitmap.asImageBitmap(),
                                    contentDescription = "Merchant Payment QR",
                                    modifier = Modifier
                                        .size(185.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.White)
                                        .padding(8.dp)
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(150.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.White)
                                        .border(1.dp, Color.LightGray, RoundedCornerShape(8.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.QrCodeScanner,
                                            contentDescription = null,
                                            modifier = Modifier.size(48.dp),
                                            tint = PrimaryBlue
                                        )
                                        Text(
                                            text = "Upload QR Photo in Portal",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color.DarkGray
                                        )
                                    }
                                }
                            }

                            val qrNote = remember { posSettingsRepo.getQrNote() }
                            if (qrNote.isNotBlank()) {
                                Text(
                                    text = qrNote,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }

                // Bottom Action Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            vehicleFound = null
                            searchQuery = ""
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("CANCEL", fontWeight = FontWeight.Bold, maxLines = 1)
                    }

                    Button(
                        onClick = {
                            isCompleting = true
                            val finalExitEpoch = System.currentTimeMillis()
                            val finalInfo = buildExitInfo(
                                sessionId = vehicle.sessionId,
                                ticketNumber = vehicle.ticketNumber,
                                vehicleNumber = vehicle.vehicleNumber,
                                vehicleType = vehicle.vehicleType,
                                entryTimeMillis = vehicle.entryTimeMillis,
                                exitTimeMillis = finalExitEpoch,
                                zoneName = vehicle.zoneName,
                                customerPhone = vehicle.customerPhone,
                                activeMember = vehicle.membership
                            )

                            coroutineScope.launch {
                                withContext(Dispatchers.IO) {
                                    val session = database.parkingSessionDao().getSessionById(finalInfo.sessionId)
                                    session?.let { s ->
                                        val updated = s.copy(
                                            status = "EXITED",
                                            exitTime = finalExitEpoch,
                                            durationMinutes = finalInfo.durationMinutes.toInt(),
                                            grossAmount = finalInfo.parkingFee,
                                            discountAmount = finalInfo.discount,
                                            netAmount = finalInfo.totalPaid,
                                            paymentStatus = if (finalInfo.totalPaid == "0.00") "WAIVED" else "PAID",
                                            paymentMethod = selectedPayment,
                                            syncStatus = "PENDING",
                                            updatedAt = finalExitEpoch
                                        )
                                        database.parkingSessionDao().updateSession(updated)
                                    }
                                }

                                // Immediately sync completed exit transaction to Client Portal Reports
                                coroutineScope.launch(Dispatchers.IO) {
                                    try { ParkingSyncService.getInstance(context).syncWithCloud() } catch (_: Exception) {}
                                }

                                // Print REAL vehicle info, REAL entry/exit time, REAL duration & fee!
                                onProcessExit(finalInfo, selectedPayment)

                                withContext(Dispatchers.Main) {
                                    isCompleting = false
                                    Toast.makeText(context, "Exit Complete & Receipt Printed!", Toast.LENGTH_SHORT).show()
                                    navController.popBackStack()
                                }
                            }
                        },
                        enabled = !isCompleting,
                        modifier = Modifier
                            .weight(2f)
                            .height(54.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (vehicle.membership != null) PrimaryBlue else SuccessGreen
                        )
                    ) {
                        if (isCompleting) {
                            CircularProgressIndicator(color = Color.White, modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                        } else {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text(
                                    text = if (vehicle.membership != null) "PASS EXIT" else "PAY & PRINT",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@Composable
fun VehicleExitDetailsCard(vehicle: ExitVehicleInfo) {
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = vehicle.vehicleNumber,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Ticket: ${vehicle.ticketNumber}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = PrimaryBlue.copy(alpha = 0.15f)
                ) {
                    Text(
                        text = vehicle.vehicleType,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        fontSize = 11.sp,
                        color = PrimaryBlue,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }

            HorizontalDivider()

            // Real-time aligned timing rows (generous width — zero text wrapping or clipping)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "Entry Time", fontSize = 13.sp, color = TextSecondary)
                    Text(
                        text = vehicle.entryTime,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "Exit Time (Live)", fontSize = 13.sp, color = TextSecondary)
                    Text(
                        text = vehicle.exitTime,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        color = SuccessGreen,
                        maxLines = 1
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "Duration", fontSize = 13.sp, color = TextSecondary)
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = PrimaryBlue.copy(alpha = 0.12f)
                    ) {
                        Text(
                            text = vehicle.duration,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = PrimaryBlue,
                            maxLines = 1
                        )
                    }
                }
            }

            // Only display entered optional details (never random/placeholder values)
            if (!vehicle.zoneName.isNullOrBlank() || !vehicle.customerPhone.isNullOrBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    vehicle.zoneName?.let { z ->
                        Text(
                            text = "Zone: $z",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    vehicle.customerPhone?.let { ph ->
                        Text(
                            text = "Phone: $ph",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(text = "Gross Parking Fee", style = MaterialTheme.typography.bodyMedium)
                Text(text = "NPR ${vehicle.parkingFee}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            }

            if (vehicle.discount != "0.00") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = "Member Discount", style = MaterialTheme.typography.bodyMedium, color = SuccessGreen)
                    Text(text = "- NPR ${vehicle.discount}", style = MaterialTheme.typography.bodyMedium, color = SuccessGreen, fontWeight = FontWeight.Bold)
                }
            }

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "TOTAL DUE", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(
                        text = "NPR ${vehicle.totalPaid}",
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        color = if (vehicle.totalPaid == "0.00") SuccessGreen else PrimaryBlue
                    )
                }
            }
        }
    }
}

@Composable
fun PaymentMethodSection(
    selectedMethod: String,
    isMemberPass: Boolean,
    enabledMethods: List<String>,
    onMethodSelected: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Payment Method",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )

        val allMethods = if (isMemberPass) {
            listOf(Triple("VIP_PASS", "👑", "VIP Pass"), Triple("CASH", "💵", "Cash"))
        } else {
            listOf(Triple("CASH", "💵", "Cash"), Triple("QR_ONLINE", "📱", "QR Pay"), Triple("CARD", "💳", "Card"))
        }

        val activeMethods = allMethods.filter { (id, _, _) ->
            enabledMethods.contains(id) || (isMemberPass && id == "VIP_PASS")
        }.ifEmpty { listOf(Triple("CASH", "💵", "Cash")) }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            activeMethods.forEach { (methodId, icon, label) ->
                val isSelected = selectedMethod == methodId
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(54.dp)
                        .clickable { onMethodSelected(methodId) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) PrimaryBlue else MaterialTheme.colorScheme.surface,
                    border = if (isSelected) null else CardDefaults.outlinedCardBorder()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 6.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(text = icon, fontSize = 16.sp)
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                            color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
