package com.changan.seatheater;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

public class MainActivity extends AppCompatActivity {
    private TextView tvStatus, tvSensorsTemp, tvAirQuality, tvLastEvent, tvFallbackReason;
    private TextView tvTempSet, tvFanSpeed, tvWheelHeat;
    private TextView tvDriverLevel, tvPassengerLevel, tvDriverVentLevel, tvPassengerVentLevel;
    private TextView tvTempThreshold, tvAutoLevel, tvTimer;

    private LinearLayout bannerFallback;
    private ImageView ivDriverHeatWaves, ivPassengerHeatWaves;
    private View vDriverBar1, vDriverBar2, vDriverBar3;
    private View vPassengerBar1, vPassengerBar2, vPassengerBar3;

    private SeekBar sbFanSpeed, sbDriver, sbPassenger, sbDriverVent, sbPassengerVent;
    private SeekBar sbTempThreshold, sbAutoLevel, sbTimer;
    private Switch swAutoStart;

    private Button btnPower, btnAc, btnMaxAc, btnAuto, btnRecirc, btnAutoRecirc;
    private Button btnDirFace, btnDirFaceFloor, btnDirFloor, btnDirDefrostFloor;
    private Button btnFrontDefrost, btnRearDefrost, btnMaxDefrost, btnIonizer, btnAutoDefog;

    private ChanganClimateController climateController;
    private ClimateState currentState = new ClimateState();
    private SharedPreferences prefs;

    private final Handler timerHandler = new Handler(Looper.getMainLooper());
    private Runnable turnOffRunnable;
    private final int[] timerOptions = {0, 5, 10, 15, 20, 30, 45};
    private boolean isSyncingUi = false;

    private final ChanganClimateController.Listener climateListener = this::renderClimateState;

    public static int computeTaps(int current, int target, boolean reverseCycle) {
        if (current == target) return 0;
        if (!reverseCycle) {
            return (target - current + 4) % 4;
        }
        int[] order = {0, 3, 2, 1};
        int curIdx = 0;
        int tgtIdx = 0;
        for (int i = 0; i < order.length; i++) {
            if (order[i] == current) curIdx = i;
            if (order[i] == target) tgtIdx = i;
        }
        return (tgtIdx - curIdx + 4) % 4;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        prefs = getSharedPreferences("seat_prefs", MODE_PRIVATE);
        climateController = ChanganClimateController.getInstance(this);

        bindViews();
        initSavedSettings();
        bindClimateActions();
        bindSeatActions();
    }

    @Override
    protected void onStart() {
        super.onStart();
        climateController.retain(climateListener);
    }

    @Override
    protected void onStop() {
        super.onStop();
        climateController.release(climateListener);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (turnOffRunnable != null) {
            timerHandler.removeCallbacks(turnOffRunnable);
        }
    }

    private void bindViews() {
        tvStatus = findViewById(R.id.tvStatus);
        tvSensorsTemp = findViewById(R.id.tvSensorsTemp);
        tvAirQuality = findViewById(R.id.tvAirQuality);
        tvLastEvent = findViewById(R.id.tvLastEvent);
        tvFallbackReason = findViewById(R.id.tvFallbackReason);
        bannerFallback = findViewById(R.id.bannerFallback);

        tvTempSet = findViewById(R.id.tvTempSet);
        tvFanSpeed = findViewById(R.id.tvFanSpeed);
        tvWheelHeat = findViewById(R.id.tvWheelHeat);

        tvDriverLevel = findViewById(R.id.tvDriverLevel);
        tvPassengerLevel = findViewById(R.id.tvPassengerLevel);
        tvDriverVentLevel = findViewById(R.id.tvDriverVentLevel);
        tvPassengerVentLevel = findViewById(R.id.tvPassengerVentLevel);
        tvTempThreshold = findViewById(R.id.tvTempThreshold);
        tvAutoLevel = findViewById(R.id.tvAutoLevel);
        tvTimer = findViewById(R.id.tvTimer);

        ivDriverHeatWaves = findViewById(R.id.ivDriverHeatWaves);
        ivPassengerHeatWaves = findViewById(R.id.ivPassengerHeatWaves);
        vDriverBar1 = findViewById(R.id.vDriverBar1);
        vDriverBar2 = findViewById(R.id.vDriverBar2);
        vDriverBar3 = findViewById(R.id.vDriverBar3);
        vPassengerBar1 = findViewById(R.id.vPassengerBar1);
        vPassengerBar2 = findViewById(R.id.vPassengerBar2);
        vPassengerBar3 = findViewById(R.id.vPassengerBar3);

        sbFanSpeed = findViewById(R.id.sbFanSpeed);
        sbDriver = findViewById(R.id.sbDriver);
        sbPassenger = findViewById(R.id.sbPassenger);
        sbDriverVent = findViewById(R.id.sbDriverVent);
        sbPassengerVent = findViewById(R.id.sbPassengerVent);
        sbTempThreshold = findViewById(R.id.sbTempThreshold);
        sbAutoLevel = findViewById(R.id.sbAutoLevel);
        sbTimer = findViewById(R.id.sbTimer);
        swAutoStart = findViewById(R.id.swAutoStart);

        btnPower = findViewById(R.id.btnPower);
        btnAc = findViewById(R.id.btnAc);
        btnMaxAc = findViewById(R.id.btnMaxAc);
        btnAuto = findViewById(R.id.btnAuto);
        btnRecirc = findViewById(R.id.btnRecirc);
        btnAutoRecirc = findViewById(R.id.btnAutoRecirc);

        btnDirFace = findViewById(R.id.btnDirFace);
        btnDirFaceFloor = findViewById(R.id.btnDirFaceFloor);
        btnDirFloor = findViewById(R.id.btnDirFloor);
        btnDirDefrostFloor = findViewById(R.id.btnDirDefrostFloor);

        btnFrontDefrost = findViewById(R.id.btnFrontDefrost);
        btnRearDefrost = findViewById(R.id.btnRearDefrost);
        btnMaxDefrost = findViewById(R.id.btnMaxDefrost);
        btnIonizer = findViewById(R.id.btnIonizer);
        btnAutoDefog = findViewById(R.id.btnAutoDefog);
    }

    private void bindClimateActions() {
        Button btnOpenStockClimate = findViewById(R.id.btnOpenStockClimate);
        btnOpenStockClimate.setOnClickListener(v -> {
            if (!ChanganClimateController.openStockClimateDeepLink(this)) {
                Toast.makeText(this, "Не найдено окно штатного климата", Toast.LENGTH_SHORT).show();
            }
        });

        Button btnEnableAccessibility = findViewById(R.id.btnEnableAccessibility);
        btnEnableAccessibility.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                Toast.makeText(this, "Включите «UNI-S Климат (Дублёр)»", Toast.LENGTH_LONG).show();
            } catch (Throwable e) {
                Toast.makeText(this, "Откройте Настройки -> Спецвозможности", Toast.LENGTH_LONG).show();
            }
        });

        findViewById(R.id.btnTempMinus).setOnClickListener(v -> {
            float cur = currentState.targetTempSet != null ? currentState.targetTempSet : 22.0f;
            climateController.setClimateTemp(cur - ChanganVehicleProperties.TEMP_STEP_C);
        });
        findViewById(R.id.btnTempPlus).setOnClickListener(v -> {
            float cur = currentState.targetTempSet != null ? currentState.targetTempSet : 22.0f;
            climateController.setClimateTemp(cur + ChanganVehicleProperties.TEMP_STEP_C);
        });

        findViewById(R.id.btnFanMinus).setOnClickListener(v ->
                climateController.setFanSpeed(currentState.getEffectiveFanSpeed() - 1));
        findViewById(R.id.btnFanPlus).setOnClickListener(v ->
                climateController.setFanSpeed(currentState.getEffectiveFanSpeed() + 1));

        sbFanSpeed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!isSyncingUi && fromUser) {
                    tvFanSpeed.setText("Вентилятор: " + progress + " (ACK: " + currentState.fanSpeedAck + ")");
                }
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (!isSyncingUi) {
                    climateController.setFanSpeed(seekBar.getProgress());
                }
            }
        });

        btnPower.setOnClickListener(v -> climateController.setPower(!currentState.powerOn));
        btnAc.setOnClickListener(v -> climateController.setAc(!currentState.acOn));
        btnMaxAc.setOnClickListener(v -> climateController.setMaxAc(!currentState.maxAcOn));
        btnAuto.setOnClickListener(v -> climateController.setAuto(!currentState.autoOn));
        btnRecirc.setOnClickListener(v -> climateController.setRecirc(!currentState.recircOn));
        btnAutoRecirc.setOnClickListener(v -> climateController.setAutoRecirc(!currentState.autoRecircOn));

        btnDirFace.setOnClickListener(v -> climateController.setFanDirection(ChanganVehicleProperties.FAN_DIR_FACE));
        btnDirFaceFloor.setOnClickListener(v -> climateController.setFanDirection(ChanganVehicleProperties.FAN_DIR_FACE_FLOOR));
        btnDirFloor.setOnClickListener(v -> climateController.setFanDirection(ChanganVehicleProperties.FAN_DIR_FLOOR));
        btnDirDefrostFloor.setOnClickListener(v -> climateController.setFanDirection(ChanganVehicleProperties.FAN_DIR_DEFROST_FLOOR));

        btnFrontDefrost.setOnClickListener(v -> climateController.setFrontDefrost(!currentState.frontDefrostOn));
        btnRearDefrost.setOnClickListener(v -> climateController.setRearDefrost(!currentState.rearDefrostOn));
        btnMaxDefrost.setOnClickListener(v -> climateController.setMaxDefrost(!currentState.maxDefrostOn));
        btnIonizer.setOnClickListener(v -> climateController.setIonizer(!currentState.ionizerOn));
        btnAutoDefog.setOnClickListener(v -> climateController.setAutoDefog(!currentState.autoDefogOn));

        findViewById(R.id.btnWheelMinus).setOnClickListener(v ->
                climateController.setSteeringWheelHeat(currentState.steeringWheelHeat - 1));
        findViewById(R.id.btnWheelPlus).setOnClickListener(v ->
                climateController.setSteeringWheelHeat(currentState.steeringWheelHeat + 1));
    }

    private void bindSeatActions() {
        sbDriver.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!isSyncingUi && fromUser) {
                    updateDriverVisual(progress, currentState.driverSeatVent);
                }
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (!isSyncingUi) {
                    applyDriverSeatHeat(seekBar.getProgress());
                    scheduleAutoOff();
                }
            }
        });

        sbPassenger.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!isSyncingUi && fromUser) {
                    updatePassengerVisual(progress, currentState.passengerSeatVent);
                }
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (!isSyncingUi) {
                    applyPassengerSeatHeat(seekBar.getProgress());
                    scheduleAutoOff();
                }
            }
        });

        sbDriverVent.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!isSyncingUi && fromUser) {
                    updateDriverVisual(currentState.driverSeatHeat, progress);
                }
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (!isSyncingUi) {
                    climateController.setSeatVent(ChanganVehicleProperties.AREA_DRIVER, seekBar.getProgress());
                }
            }
        });

        sbPassengerVent.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!isSyncingUi && fromUser) {
                    updatePassengerVisual(currentState.passengerSeatHeat, progress);
                }
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (!isSyncingUi) {
                    climateController.setSeatVent(ChanganVehicleProperties.AREA_PASSENGER, seekBar.getProgress());
                }
            }
        });

        findViewById(R.id.btnDriverMax).setOnClickListener(v -> {
            applyDriverSeatHeat(3);
            scheduleAutoOff();
        });

        findViewById(R.id.btnPassengerMax).setOnClickListener(v -> {
            applyPassengerSeatHeat(3);
            scheduleAutoOff();
        });

        findViewById(R.id.btnTurnOnAllMax).setOnClickListener(v -> {
            if (shouldUseAccessibilityFallback()) {
                int curD = prefs.getInt("driver_level", 0);
                int curP = prefs.getInt("passenger_level", 0);
                int tapsD = computeTaps(curD, 3, true);
                int tapsP = computeTaps(curP, 3, true);
                prefs.edit().putInt("driver_level", 3).putInt("passenger_level", 3).apply();
                if (tapsD > 0 || tapsP > 0) {
                    runAccessibilityCommand(SeatAccessibilityService.ZONE_BOTH, tapsD, tapsP);
                }
            } else {
                prefs.edit().putInt("driver_level", 3).putInt("passenger_level", 3).apply();
                climateController.setSeatHeat(ChanganVehicleProperties.AREA_DRIVER, 3);
                climateController.setSeatHeat(ChanganVehicleProperties.AREA_PASSENGER, 3);
            }
            scheduleAutoOff();
            Toast.makeText(this, "Оба сиденья включены на максимум (3)", Toast.LENGTH_SHORT).show();
        });

        findViewById(R.id.btnTurnOffAll).setOnClickListener(v -> {
            if (turnOffRunnable != null) timerHandler.removeCallbacks(turnOffRunnable);
            if (shouldUseAccessibilityFallback()) {
                int curD = prefs.getInt("driver_level", 0);
                int curP = prefs.getInt("passenger_level", 0);
                int tapsD = computeTaps(curD, 0, true);
                int tapsP = computeTaps(curP, 0, true);
                prefs.edit().putInt("driver_level", 0).putInt("passenger_level", 0).apply();
                if (tapsD > 0 || tapsP > 0) {
                    runAccessibilityCommand(SeatAccessibilityService.ZONE_BOTH, tapsD, tapsP);
                }
            } else {
                prefs.edit().putInt("driver_level", 0).putInt("passenger_level", 0).apply();
                climateController.setSeatHeat(ChanganVehicleProperties.AREA_DRIVER, 0);
                climateController.setSeatHeat(ChanganVehicleProperties.AREA_PASSENGER, 0);
                climateController.setSeatVent(ChanganVehicleProperties.AREA_DRIVER, 0);
                climateController.setSeatVent(ChanganVehicleProperties.AREA_PASSENGER, 0);
            }
            Toast.makeText(this, "Подогрев и вентиляция выключены", Toast.LENGTH_SHORT).show();
        });

        findViewById(R.id.btnFloating).setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                Intent intent = new Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())
                );
                startActivity(intent);
                Toast.makeText(this, "Разрешите показ поверх других окон и нажмите ещё раз", Toast.LENGTH_LONG).show();
            } else {
                Intent serviceIntent = new Intent(this, FloatingSeatService.class);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent);
                } else {
                    startService(serviceIntent);
                }
                Toast.makeText(this, "Плавающая кнопка включена", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void applyDriverSeatHeat(int target) {
        if (shouldUseAccessibilityFallback()) {
            int cur = prefs.getInt("driver_level", 0);
            int taps = computeTaps(cur, target, true);
            prefs.edit().putInt("driver_level", target).apply();
            updateDriverVisual(target, currentState.driverSeatVent);
            if (taps > 0) {
                runAccessibilityCommand(SeatAccessibilityService.ZONE_DRIVER, taps, 0);
            }
        } else {
            prefs.edit().putInt("driver_level", target).apply();
            climateController.setSeatHeat(ChanganVehicleProperties.AREA_DRIVER, target);
        }
    }

    private void applyPassengerSeatHeat(int target) {
        if (shouldUseAccessibilityFallback()) {
            int cur = prefs.getInt("passenger_level", 0);
            int taps = computeTaps(cur, target, true);
            prefs.edit().putInt("passenger_level", target).apply();
            updatePassengerVisual(target, currentState.passengerSeatVent);
            if (taps > 0) {
                runAccessibilityCommand(SeatAccessibilityService.ZONE_PASSENGER, 0, taps);
            }
        } else {
            prefs.edit().putInt("passenger_level", target).apply();
            climateController.setSeatHeat(ChanganVehicleProperties.AREA_PASSENGER, target);
        }
    }

    private boolean shouldUseAccessibilityFallback() {
        return (currentState.connectionStatus == ClimateState.ConnectionStatus.SECURITY_ERROR
                || currentState.connectionStatus == ClimateState.ConnectionStatus.UNAVAILABLE)
                && SeatAccessibilityService.isConnected();
    }

    private void runAccessibilityCommand(int zone, int tapsDriver, int tapsPassenger) {
        SeatAccessibilityService svc = SeatAccessibilityService.getInstance();
        if (svc == null) {
            Toast.makeText(this, "Нет прав CarService и не включены Спецвозможности", Toast.LENGTH_LONG).show();
            return;
        }
        svc.triggerSeatHeat(zone, tapsDriver, tapsPassenger, true);
    }

    private void renderClimateState(ClimateState state) {
        currentState = state;
        isSyncingUi = true;
        try {
            switch (state.connectionStatus) {
                case CONNECTED:
                    tvStatus.setText(state.canSensorsActive
                            ? "CarService: Подключён · CAN активен"
                            : "CarService: Подключён · Стенд (датчики 255)");
                    tvStatus.setTextColor(Color.parseColor("#7AE0C4"));
                    bannerFallback.setVisibility(View.GONE);
                    break;
                case SECURITY_ERROR:
                    tvStatus.setText("CarService: SecurityException (нет привилегированных прав)");
                    tvStatus.setTextColor(Color.parseColor("#FF7043"));
                    tvFallbackReason.setText("Система отклонила доступ к CarService (SecurityException). "
                            + "Нажмите «Штатный климат» или включите «Спецвозможности» для сидений.");
                    bannerFallback.setVisibility(View.VISIBLE);
                    break;
                case UNAVAILABLE:
                    tvStatus.setText("CarService: Недоступен на этом устройстве");
                    tvStatus.setTextColor(Color.parseColor("#FFB74D"));
                    tvFallbackReason.setText(state.statusMessage + ". Используйте «Штатный климат» или «Спецвозможности».");
                    bannerFallback.setVisibility(View.VISIBLE);
                    break;
                case CONNECTING:
                    tvStatus.setText("CarService: Подключение...");
                    tvStatus.setTextColor(Color.parseColor("#FFB74D"));
                    bannerFallback.setVisibility(View.GONE);
                    break;
                default:
                    tvStatus.setText("CarService: Отключён");
                    tvStatus.setTextColor(Color.parseColor("#8C93A2"));
                    bannerFallback.setVisibility(View.GONE);
                    break;
            }

            tvSensorsTemp.setText("Салон: "
                    + ChanganVehicleProperties.formatTempInt(state.cabinTemp)
                    + "  ·  Улица: "
                    + ChanganVehicleProperties.formatTempInt(state.getEffectiveOutsideTemp()));

            tvAirQuality.setText("Воздух (салон / улица): "
                    + ChanganVehicleProperties.formatAirQuality(state.airQualityIn)
                    + " / "
                    + ChanganVehicleProperties.formatAirQuality(state.airQualityOut));

            tvLastEvent.setText("HAL: " + state.lastEventLog);

            tvTempSet.setText(ChanganVehicleProperties.formatTempSet(state.targetTempSet));

            int fanDisplay = state.getEffectiveFanSpeed();
            tvFanSpeed.setText("Вентилятор: " + fanDisplay + " (ACK: " + state.fanSpeedAck + ")");
            sbFanSpeed.setProgress(fanDisplay);

            tvWheelHeat.setText("Руль: " + (state.steeringWheelHeat > 0 ? "+" + state.steeringWheelHeat : state.steeringWheelHeat));

            styleToggleButton(btnPower, state.powerOn, "#7AE0C4", "#15171D");
            styleToggleButton(btnAc, state.acOn, "#42A5F5", "#FFFFFF");
            styleToggleButton(btnMaxAc, state.maxAcOn, "#29B6F6", "#15171D");
            styleToggleButton(btnAuto, state.autoOn, "#7AE0C4", "#15171D");
            styleToggleButton(btnRecirc, state.recircOn, "#FFB74D", "#15171D");
            styleToggleButton(btnAutoRecirc, state.autoRecircOn, "#FFB74D", "#15171D");

            styleToggleButton(btnDirFace, state.fanDirection == ChanganVehicleProperties.FAN_DIR_FACE, "#7AE0C4", "#15171D");
            styleToggleButton(btnDirFaceFloor, state.fanDirection == ChanganVehicleProperties.FAN_DIR_FACE_FLOOR, "#7AE0C4", "#15171D");
            styleToggleButton(btnDirFloor, state.fanDirection == ChanganVehicleProperties.FAN_DIR_FLOOR, "#7AE0C4", "#15171D");
            styleToggleButton(btnDirDefrostFloor, state.fanDirection == ChanganVehicleProperties.FAN_DIR_DEFROST_FLOOR, "#7AE0C4", "#15171D");

            styleToggleButton(btnFrontDefrost, state.frontDefrostOn, "#FF7043", "#FFFFFF");
            styleToggleButton(btnRearDefrost, state.rearDefrostOn, "#FF7043", "#FFFFFF");
            styleToggleButton(btnMaxDefrost, state.maxDefrostOn, "#E64A19", "#FFFFFF");
            styleToggleButton(btnIonizer, state.ionizerOn, "#66BB6A", "#15171D");
            styleToggleButton(btnAutoDefog, state.autoDefogOn, "#7AE0C4", "#15171D");

            int driverHeat = state.connectionStatus == ClimateState.ConnectionStatus.CONNECTED
                    ? state.driverSeatHeat
                    : prefs.getInt("driver_level", state.driverSeatHeat);
            int passengerHeat = state.connectionStatus == ClimateState.ConnectionStatus.CONNECTED
                    ? state.passengerSeatHeat
                    : prefs.getInt("passenger_level", state.passengerSeatHeat);

            sbDriver.setProgress(driverHeat);
            sbPassenger.setProgress(passengerHeat);
            sbDriverVent.setProgress(state.driverSeatVent);
            sbPassengerVent.setProgress(state.passengerSeatVent);

            updateDriverVisual(driverHeat, state.driverSeatVent);
            updatePassengerVisual(passengerHeat, state.passengerSeatVent);
        } finally {
            isSyncingUi = false;
        }
    }

    private void styleToggleButton(Button btn, boolean active, String activeBgHex, String activeTextHex) {
        if (active) {
            btn.setBackgroundTintList(ColorStateList.valueOf(Color.parseColor(activeBgHex)));
            btn.setTextColor(Color.parseColor(activeTextHex));
        } else {
            btn.setBackgroundTintList(ColorStateList.valueOf(Color.parseColor("#232732")));
            btn.setTextColor(Color.parseColor("#D0D5DF"));
        }
    }

    private void initSavedSettings() {
        swAutoStart.setChecked(prefs.getBoolean("auto_start", false));
        swAutoStart.setOnCheckedChangeListener((buttonView, isChecked) ->
                prefs.edit().putBoolean("auto_start", isChecked).apply());

        int threshold = prefs.getInt("temp_threshold", 5);
        int thresholdProgress = Math.max(0, Math.min(50, threshold + 30));
        sbTempThreshold.setProgress(thresholdProgress);
        updateThresholdLabel(threshold);
        sbTempThreshold.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int t = progress - 30;
                updateThresholdLabel(t);
                prefs.edit().putInt("temp_threshold", t).apply();
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        int autoLvl = Math.max(1, Math.min(3, prefs.getInt("auto_start_level", 3)));
        sbAutoLevel.setProgress(autoLvl - 1);
        updateAutoLevelLabel(autoLvl);
        sbAutoLevel.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int lvl = Math.max(1, Math.min(3, progress + 1));
                updateAutoLevelLabel(lvl);
                prefs.edit().putInt("auto_start_level", lvl).apply();
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        int savedTimerIdx = Math.max(0, Math.min(timerOptions.length - 1, prefs.getInt("timer_idx", 3)));
        sbTimer.setProgress(savedTimerIdx);
        updateTimerLabel(timerOptions[savedTimerIdx]);
        sbTimer.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int idx = Math.max(0, Math.min(timerOptions.length - 1, progress));
                int mins = timerOptions[idx];
                updateTimerLabel(mins);
                prefs.edit().putInt("timer_idx", idx).putInt("timer_minutes", mins).apply();
                scheduleAutoOff();
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
    }

    private void updateDriverVisual(int heat, int vent) {
        updateSeatVisual(
                ivDriverHeatWaves,
                vDriverBar1,
                vDriverBar2,
                vDriverBar3,
                tvDriverLevel,
                tvDriverVentLevel,
                heat,
                vent
        );
    }

    private void updatePassengerVisual(int heat, int vent) {
        updateSeatVisual(
                ivPassengerHeatWaves,
                vPassengerBar1,
                vPassengerBar2,
                vPassengerBar3,
                tvPassengerLevel,
                tvPassengerVentLevel,
                heat,
                vent
        );
    }

    private void updateSeatVisual(
            ImageView waves,
            View bar1,
            View bar2,
            View bar3,
            TextView heatLabel,
            TextView ventLabel,
            int heat,
            int vent
    ) {
        int waveColor;
        float waveAlpha;
        int labelColor;
        String heatText;

        switch (heat) {
            case 1:
                waveColor = Color.parseColor("#FF9E44");
                waveAlpha = 0.85f;
                labelColor = Color.parseColor("#FF9E44");
                heatText = "Подогрев: Ур. 1 (Слабый)";
                break;
            case 2:
                waveColor = Color.parseColor("#FF6D3B");
                waveAlpha = 0.95f;
                labelColor = Color.parseColor("#FF6D3B");
                heatText = "Подогрев: Ур. 2 (Средний)";
                break;
            case 3:
                waveColor = Color.parseColor("#FF3D28");
                waveAlpha = 1.0f;
                labelColor = Color.parseColor("#FF4530");
                heatText = "Подогрев: Ур. 3 (Максимум)";
                break;
            default:
                if (vent > 0) {
                    waveColor = Color.parseColor("#42A5F5");
                    waveAlpha = 0.85f;
                } else {
                    waveColor = Color.parseColor("#6D7380");
                    waveAlpha = 0.40f;
                }
                labelColor = Color.parseColor("#8C93A2");
                heatText = "Подогрев: Выкл (0)";
                break;
        }

        waves.setColorFilter(waveColor);
        waves.setAlpha(waveAlpha);
        heatLabel.setText(heatText);
        heatLabel.setTextColor(labelColor);

        if (vent > 0) {
            ventLabel.setText("Вентиляция: Ур. " + vent);
            ventLabel.setTextColor(Color.parseColor("#42A5F5"));
        } else {
            ventLabel.setText("Вентиляция: Выкл (0)");
            ventLabel.setTextColor(Color.parseColor("#8C93A2"));
        }

        int barLevel = heat > 0 ? heat : vent;
        int activeBar = heat > 0 ? Color.parseColor("#FF4530") : Color.parseColor("#42A5F5");
        int inactiveBar = Color.parseColor("#2E323E");
        bar1.setBackgroundColor(barLevel >= 1 ? activeBar : inactiveBar);
        bar2.setBackgroundColor(barLevel >= 2 ? activeBar : inactiveBar);
        bar3.setBackgroundColor(barLevel >= 3 ? activeBar : inactiveBar);
    }

    private void updateThresholdLabel(int threshold) {
        String sign = threshold > 0 ? "+" + threshold : String.valueOf(threshold);
        tvTempThreshold.setText("Порог температуры на улице: ≤ " + sign + " °C");
    }

    private void updateAutoLevelLabel(int level) {
        String suffix = level == 1 ? "(Слабый)" : (level == 2 ? "(Средний)" : "(Максимум)");
        tvAutoLevel.setText("Уровень при автозапуске: " + level + " " + suffix);
    }

    private void updateTimerLabel(int mins) {
        tvTimer.setText(mins == 0 ? "Таймер автоотключения: Выкл" : "Таймер автоотключения: " + mins + " мин");
    }

    private void scheduleAutoOff() {
        if (turnOffRunnable != null) timerHandler.removeCallbacks(turnOffRunnable);
        int idx = Math.max(0, Math.min(timerOptions.length - 1, sbTimer.getProgress()));
        int mins = timerOptions[idx];
        if (mins > 0 && (sbDriver.getProgress() > 0 || sbPassenger.getProgress() > 0)) {
            turnOffRunnable = () -> {
                if (shouldUseAccessibilityFallback()) {
                    int curD = prefs.getInt("driver_level", 0);
                    int curP = prefs.getInt("passenger_level", 0);
                    int tapsD = computeTaps(curD, 0, true);
                    int tapsP = computeTaps(curP, 0, true);
                    prefs.edit().putInt("driver_level", 0).putInt("passenger_level", 0).apply();
                    if (tapsD > 0 || tapsP > 0) {
                        runAccessibilityCommand(SeatAccessibilityService.ZONE_BOTH, tapsD, tapsP);
                    }
                } else {
                    prefs.edit().putInt("driver_level", 0).putInt("passenger_level", 0).apply();
                    climateController.setSeatHeat(ChanganVehicleProperties.AREA_DRIVER, 0);
                    climateController.setSeatHeat(ChanganVehicleProperties.AREA_PASSENGER, 0);
                }
            };
            timerHandler.postDelayed(turnOffRunnable, mins * 60 * 1000L);
        }
    }
}
