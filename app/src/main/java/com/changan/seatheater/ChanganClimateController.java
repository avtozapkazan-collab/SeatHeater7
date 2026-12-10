package com.changan.seatheater;

import android.car.Car;
import android.car.hardware.CarPropertyConfig;
import android.car.hardware.CarPropertyValue;
import android.car.hardware.property.CarPropertyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ChanganClimateController {
    private static final String TAG = "ChanganClimateCtrl";

    public interface Listener {
        void onClimateStateChanged(ClimateState state);
    }

    private static volatile ChanganClimateController instance;

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Set<Listener> listeners = new CopyOnWriteArraySet<>();
    private final Object lock = new Object();

    private final ClimateState state = new ClimateState();
    private int retainCount = 0;

    private Car car;
    private CarPropertyManager propertyManager;
    private boolean callbacksRegistered = false;
    private int singleZoneTempArea = ChanganVehicleProperties.AREA_FRONT_ROW;

    private ChanganClimateController(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public static ChanganClimateController getInstance(Context context) {
        if (instance == null) {
            synchronized (ChanganClimateController.class) {
                if (instance == null) {
                    instance = new ChanganClimateController(context);
                }
            }
        }
        return instance;
    }

    public ClimateState getCurrentState() {
        synchronized (lock) {
            return state.copy();
        }
    }

    public void retain(Listener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
        boolean shouldConnect;
        synchronized (lock) {
            retainCount++;
            shouldConnect = (retainCount == 1) || (car == null);
        }
        if (shouldConnect) {
            connect();
        } else {
            notifyListener(listener);
        }
    }

    public void release(Listener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
        boolean shouldDisconnect;
        synchronized (lock) {
            if (retainCount > 0) retainCount--;
            shouldDisconnect = (retainCount == 0);
        }
        if (shouldDisconnect) {
            disconnect();
        }
    }

    private final ServiceConnection carConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            ioExecutor.execute(() -> {
                try {
                    Car currentCar;
                    synchronized (lock) {
                        currentCar = car;
                    }
                    if (currentCar == null) return;

                    Object mgr = currentCar.getCarManager(Car.PROPERTY_SERVICE);
                    if (!(mgr instanceof CarPropertyManager)) {
                        updateConnection(
                                ClimateState.ConnectionStatus.UNAVAILABLE,
                                "CarPropertyManager недоступен",
                                "getCarManager(\"property\") вернул null"
                        );
                        return;
                    }

                    synchronized (lock) {
                        propertyManager = (CarPropertyManager) mgr;
                        state.connectionStatus = ClimateState.ConnectionStatus.CONNECTED;
                        state.statusMessage = "CarService подключён";
                        state.lastEventLog = "Подписка на свойства Changan HVAC...";
                    }
                    detectTempAreaId((CarPropertyManager) mgr);
                    notifyAllListeners();

                    registerAllCallbacks();
                    syncAllInitialValues();
                } catch (SecurityException se) {
                    handleSecurityException("CarService.getCarManager", se);
                } catch (Throwable t) {
                    Log.e(TAG, "onServiceConnected error", t);
                    updateConnection(
                            ClimateState.ConnectionStatus.UNAVAILABLE,
                            "Ошибка CarService: " + safeMsg(t),
                            "Исключение подключения: " + safeMsg(t)
                    );
                }
            });
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            synchronized (lock) {
                propertyManager = null;
                callbacksRegistered = false;
                state.connectionStatus = ClimateState.ConnectionStatus.DISCONNECTED;
                state.statusMessage = "CarService отключён";
            }
            notifyAllListeners();
        }
    };

    private void detectTempAreaId(CarPropertyManager mgr) {
        try {
            List<CarPropertyConfig> configs = mgr.getPropertyList();
            if (configs == null) return;
            for (CarPropertyConfig cfg : configs) {
                if (cfg != null && cfg.getPropertyId() == ChanganVehicleProperties.HVAC_TEMPERATURE_SET) {
                    int[] areas = cfg.getAreaIds();
                    if (areas != null && areas.length > 0) {
                        int chosen = areas[0];
                        for (int a : areas) {
                            if (a == ChanganVehicleProperties.AREA_FRONT_ROW) {
                                chosen = a;
                                break;
                            }
                            if (a == ChanganVehicleProperties.AREA_DRIVER) {
                                chosen = a;
                            }
                        }
                        synchronized (lock) {
                            singleZoneTempArea = chosen;
                        }
                    }
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private final CarPropertyManager.CarPropertyEventCallback propertyCallback =
            new CarPropertyManager.CarPropertyEventCallback() {
                @Override
                public void onChangeEvent(CarPropertyValue value) {
                    if (value == null) return;
                    applyPropertyValue(value);
                }

                @Override
                public void onErrorEvent(int propId, int zone) {
                    String msg = "Ошибка HAL для "
                            + ChanganVehicleProperties.hex(propId)
                            + " (Area " + ChanganVehicleProperties.hex(zone) + ")";
                    Log.w(TAG, msg);
                    synchronized (lock) {
                        state.lastEventLog = msg;
                    }
                    notifyAllListeners();
                }
            };

    private void connect() {
        synchronized (lock) {
            if (car != null && car.isConnected()) {
                return;
            }
            state.connectionStatus = ClimateState.ConnectionStatus.CONNECTING;
            state.statusMessage = "Подключение к CarService...";
        }
        notifyAllListeners();

        try {
            Car created = Car.createCar(appContext, carConnection);
            if (created == null) {
                updateConnection(
                        ClimateState.ConnectionStatus.UNAVAILABLE,
                        "Car.createCar() недоступен на этом устройстве",
                        "Системный android.car.jar не активен"
                );
                return;
            }
            synchronized (lock) {
                car = created;
            }
            created.connect();
        } catch (SecurityException se) {
            handleSecurityException("Car.createCar", se);
        } catch (NoClassDefFoundError ncdf) {
            updateConnection(
                    ClimateState.ConnectionStatus.UNAVAILABLE,
                    "Нет системной библиотеки android.car",
                    "Обычный Android без android.car.jar"
            );
        } catch (Throwable t) {
            Log.e(TAG, "Car connect failed", t);
            updateConnection(
                    ClimateState.ConnectionStatus.UNAVAILABLE,
                    "Не удалось подключиться к CarService",
                    safeMsg(t)
            );
        }
    }

    private void disconnect() {
        CarPropertyManager mgr;
        Car currentCar;
        synchronized (lock) {
            mgr = propertyManager;
            currentCar = car;
            propertyManager = null;
            car = null;
            callbacksRegistered = false;
            state.connectionStatus = ClimateState.ConnectionStatus.DISCONNECTED;
            state.statusMessage = "CarService отключён";
        }
        if (mgr != null) {
            try {
                mgr.unregisterCallback(propertyCallback);
            } catch (Throwable ignored) {
            }
        }
        if (currentCar != null) {
            try {
                if (currentCar.isConnected()) {
                    currentCar.disconnect();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void registerAllCallbacks() {
        CarPropertyManager mgr;
        synchronized (lock) {
            mgr = propertyManager;
            if (mgr == null || callbacksRegistered) return;
        }
        int registeredCount = 0;
        for (int propId : ChanganVehicleProperties.ALL_OBSERVED_PROPERTIES) {
            try {
                boolean ok = mgr.registerCallback(
                        propertyCallback,
                        propId,
                        CarPropertyManager.SENSOR_RATE_ONCHANGE
                );
                if (ok) registeredCount++;
            } catch (SecurityException se) {
                handleSecurityException("registerCallback " + ChanganVehicleProperties.hex(propId), se);
                return;
            } catch (Throwable t) {
                Log.d(TAG, "Skip callback " + ChanganVehicleProperties.hex(propId) + ": " + t.getMessage());
            }
        }
        synchronized (lock) {
            callbacksRegistered = true;
            state.lastEventLog = "Подписано свойств: " + registeredCount
                    + "/" + ChanganVehicleProperties.ALL_OBSERVED_PROPERTIES.length;
        }
        notifyAllListeners();
    }

    public void syncAllInitialValues() {
        ioExecutor.execute(() -> {
            CarPropertyManager mgr;
            int tempArea;
            synchronized (lock) {
                mgr = propertyManager;
                tempArea = singleZoneTempArea;
            }
            if (mgr == null) return;

            readPropSafe(mgr, ChanganVehicleProperties.HVAC_IN_OUT_TEMP, ChanganVehicleProperties.AREA_CABIN);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_IN_OUT_TEMP, ChanganVehicleProperties.AREA_OUTSIDE);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_AIR_QUALITY_IN_OUT_CAR, ChanganVehicleProperties.AREA_CABIN);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_AIR_QUALITY_IN_OUT_CAR, ChanganVehicleProperties.AREA_OUTSIDE);
            for (int area : ChanganVehicleProperties.HU_ENV_AREAS) {
                readPropSafe(mgr, ChanganVehicleProperties.HU_ENVIRONMENTAL_TEMP, area);
            }

            readPropSafe(mgr, ChanganVehicleProperties.HVAC_POWER_ON, ChanganVehicleProperties.AREA_FRONT_ROW);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_AC_ON, ChanganVehicleProperties.AREA_FRONT_ROW);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_MAX_AC_ON, ChanganVehicleProperties.AREA_FRONT_ROW);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_AUTO_ON, ChanganVehicleProperties.AREA_FRONT_ROW);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_RECIRC_ON, ChanganVehicleProperties.AREA_FRONT_ROW);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_AUTO_RECIRC_ON, ChanganVehicleProperties.AREA_ALL_HVAC);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_FAN_SPEED, ChanganVehicleProperties.AREA_FRONT_ROW);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_FAN_SPEED_ACK, ChanganVehicleProperties.AREA_FRONT_ROW);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_FAN_DIRECTION, ChanganVehicleProperties.AREA_FRONT_ROW);

            readPropSafe(mgr, ChanganVehicleProperties.HVAC_TEMPERATURE_SET, tempArea);
            if (tempArea != ChanganVehicleProperties.AREA_DRIVER) {
                readPropSafe(mgr, ChanganVehicleProperties.HVAC_TEMPERATURE_SET, ChanganVehicleProperties.AREA_DRIVER);
            }

            readPropSafe(mgr, ChanganVehicleProperties.HVAC_DEFROSTER, ChanganVehicleProperties.AREA_WINDSHIELD_FRONT);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_DEFROSTER, ChanganVehicleProperties.AREA_WINDSHIELD_REAR);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_MAX_DEFROST_ON, ChanganVehicleProperties.AREA_ALL_HVAC);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_SEAT_TEMPERATURE, ChanganVehicleProperties.AREA_DRIVER);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_SEAT_TEMPERATURE, ChanganVehicleProperties.AREA_PASSENGER);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_SEAT_VENTILATION, ChanganVehicleProperties.AREA_DRIVER);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_SEAT_VENTILATION, ChanganVehicleProperties.AREA_PASSENGER);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_STEERING_WHEEL_HEAT, ChanganVehicleProperties.AREA_GLOBAL);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_ION_GENERATOR_ON, ChanganVehicleProperties.AREA_GLOBAL);
            readPropSafe(mgr, ChanganVehicleProperties.HVAC_AUTO_DEFOG_SWITCH, ChanganVehicleProperties.AREA_GLOBAL);
        });
    }

    private void readPropSafe(CarPropertyManager mgr, int propId, int areaId) {
        try {
            CarPropertyValue<?> val = mgr.getProperty(propId, areaId);
            if (val != null) {
                applyPropertyValue(val);
            }
        } catch (SecurityException se) {
            handleSecurityException("getProperty " + ChanganVehicleProperties.hex(propId), se);
        } catch (Throwable ignored) {
        }
    }

    private void applyPropertyValue(CarPropertyValue<?> propValue) {
        int propId = propValue.getPropertyId();
        int areaId = propValue.getAreaId();
        boolean isAvailable = propValue.getStatus() == CarPropertyValue.STATUS_AVAILABLE;
        Object raw = propValue.getValue();

        synchronized (lock) {
            switch (propId) {
                case ChanganVehicleProperties.HVAC_IN_OUT_TEMP: {
                    Integer temp = isAvailable ? parseValidTemp(raw) : null;
                    if (areaId == ChanganVehicleProperties.AREA_CABIN) {
                        state.cabinTemp = temp;
                    } else if (areaId == ChanganVehicleProperties.AREA_OUTSIDE) {
                        state.outsideTemp = temp;
                    }
                    state.canSensorsActive = (state.cabinTemp != null || state.outsideTemp != null || state.huEnvTemp != null);
                    break;
                }
                case ChanganVehicleProperties.HVAC_AIR_QUALITY_IN_OUT_CAR: {
                    Integer aq = isAvailable ? parseValidAirQuality(raw) : null;
                    if (areaId == ChanganVehicleProperties.AREA_CABIN) {
                        state.airQualityIn = aq;
                    } else if (areaId == ChanganVehicleProperties.AREA_OUTSIDE) {
                        state.airQualityOut = aq;
                    }
                    break;
                }
                case ChanganVehicleProperties.HU_ENVIRONMENTAL_TEMP: {
                    Integer env = isAvailable ? parseValidTemp(raw) : null;
                    if (env != null || state.huEnvTemp == null) {
                        state.huEnvTemp = env;
                    }
                    state.canSensorsActive = (state.cabinTemp != null || state.outsideTemp != null || state.huEnvTemp != null);
                    break;
                }
                case ChanganVehicleProperties.HVAC_POWER_ON:
                    if (isAvailable) state.powerOn = asInt(raw, 0) == 1;
                    break;
                case ChanganVehicleProperties.HVAC_AC_ON:
                    if (isAvailable) state.acOn = asInt(raw, 0) == 1;
                    break;
                case ChanganVehicleProperties.HVAC_MAX_AC_ON:
                    if (isAvailable) state.maxAcOn = asInt(raw, 0) == 1;
                    break;
                case ChanganVehicleProperties.HVAC_AUTO_ON:
                    if (isAvailable) state.autoOn = asInt(raw, 0) == 1;
                    break;
                case ChanganVehicleProperties.HVAC_RECIRC_ON:
                    if (isAvailable) state.recircOn = asInt(raw, 0) == 1;
                    break;
                case ChanganVehicleProperties.HVAC_AUTO_RECIRC_ON:
                    if (isAvailable) state.autoRecircOn = asBoolean(raw, false);
                    break;
                case ChanganVehicleProperties.HVAC_FAN_SPEED:
                    if (isAvailable) state.fanSpeedTarget = clamp(asInt(raw, 0), 0, ChanganVehicleProperties.FAN_SPEED_MAX);
                    break;
                case ChanganVehicleProperties.HVAC_FAN_SPEED_ACK:
                    if (isAvailable) state.fanSpeedAck = clamp(asInt(raw, 0), 0, ChanganVehicleProperties.FAN_SPEED_MAX);
                    break;
                case ChanganVehicleProperties.HVAC_FAN_DIRECTION:
                    if (isAvailable) state.fanDirection = asInt(raw, ChanganVehicleProperties.FAN_DIR_FACE);
                    break;
                case ChanganVehicleProperties.HVAC_TEMPERATURE_SET: {
                    if (isAvailable) {
                        Float t = parseValidSetTemp(raw);
                        if (t != null) {
                            state.targetTempSet = t;
                        }
                    }
                    break;
                }
                case ChanganVehicleProperties.HVAC_DEFROSTER:
                    if (isAvailable) {
                        boolean on = asInt(raw, 0) == 1;
                        if (areaId == ChanganVehicleProperties.AREA_WINDSHIELD_FRONT) {
                            state.frontDefrostOn = on;
                        } else if (areaId == ChanganVehicleProperties.AREA_WINDSHIELD_REAR) {
                            state.rearDefrostOn = on;
                        }
                    }
                    break;
                case ChanganVehicleProperties.HVAC_MAX_DEFROST_ON:
                    if (isAvailable) state.maxDefrostOn = asBoolean(raw, false);
                    break;
                case ChanganVehicleProperties.HVAC_SEAT_TEMPERATURE:
                    if (isAvailable) {
                        int lvl = clamp(asInt(raw, 0), 0, 3);
                        if (areaId == ChanganVehicleProperties.AREA_DRIVER) {
                            state.driverSeatHeat = lvl;
                        } else if (areaId == ChanganVehicleProperties.AREA_PASSENGER) {
                            state.passengerSeatHeat = lvl;
                        }
                    }
                    break;
                case ChanganVehicleProperties.HVAC_SEAT_VENTILATION:
                    if (isAvailable) {
                        int lvl = clamp(asInt(raw, 0), 0, 3);
                        if (areaId == ChanganVehicleProperties.AREA_DRIVER) {
                            state.driverSeatVent = lvl;
                        } else if (areaId == ChanganVehicleProperties.AREA_PASSENGER) {
                            state.passengerSeatVent = lvl;
                        }
                    }
                    break;
                case ChanganVehicleProperties.HVAC_STEERING_WHEEL_HEAT:
                    if (isAvailable) state.steeringWheelHeat = clamp(asInt(raw, 0), -2, 2);
                    break;
                case ChanganVehicleProperties.HVAC_ION_GENERATOR_ON:
                    if (isAvailable) state.ionizerOn = asInt(raw, 0) == 1;
                    break;
                case ChanganVehicleProperties.HVAC_AUTO_DEFOG_SWITCH:
                    if (isAvailable) state.autoDefogOn = asInt(raw, 0) == 1;
                    break;
                default:
                    break;
            }
        }
        notifyAllListeners();
    }

    // Команды управления 1-зонным климатом

    public void setPower(boolean on) {
        sendInt(ChanganVehicleProperties.HVAC_POWER_ON, ChanganVehicleProperties.AREA_FRONT_ROW, on ? 1 : 0,
                () -> state.powerOn = on);
    }

    public void setAc(boolean on) {
        sendInt(ChanganVehicleProperties.HVAC_AC_ON, ChanganVehicleProperties.AREA_FRONT_ROW, on ? 1 : 0,
                () -> state.acOn = on);
    }

    public void setMaxAc(boolean on) {
        sendInt(ChanganVehicleProperties.HVAC_MAX_AC_ON, ChanganVehicleProperties.AREA_FRONT_ROW, on ? 1 : 0,
                () -> state.maxAcOn = on);
    }

    public void setAuto(boolean on) {
        sendInt(ChanganVehicleProperties.HVAC_AUTO_ON, ChanganVehicleProperties.AREA_FRONT_ROW, on ? 1 : 0,
                () -> state.autoOn = on);
    }

    public void setRecirc(boolean on) {
        sendInt(ChanganVehicleProperties.HVAC_RECIRC_ON, ChanganVehicleProperties.AREA_FRONT_ROW, on ? 1 : 0,
                () -> state.recircOn = on);
    }

    public void setAutoRecirc(boolean on) {
        sendBoolean(ChanganVehicleProperties.HVAC_AUTO_RECIRC_ON, ChanganVehicleProperties.AREA_ALL_HVAC, on,
                () -> state.autoRecircOn = on);
    }

    public void setFanSpeed(int speed) {
        int clamped = clamp(speed, ChanganVehicleProperties.FAN_SPEED_MIN, ChanganVehicleProperties.FAN_SPEED_MAX);
        sendInt(ChanganVehicleProperties.HVAC_FAN_SPEED, ChanganVehicleProperties.AREA_FRONT_ROW, clamped,
                () -> state.fanSpeedTarget = clamped);
    }

    public void setFanDirection(int direction) {
        sendInt(ChanganVehicleProperties.HVAC_FAN_DIRECTION, ChanganVehicleProperties.AREA_FRONT_ROW, direction,
                () -> state.fanDirection = direction);
    }

    public void setClimateTemp(float temp) {
        float clamped = clampTemp(temp);
        int targetArea;
        synchronized (lock) {
            targetArea = singleZoneTempArea;
        }
        sendFloat(ChanganVehicleProperties.HVAC_TEMPERATURE_SET, targetArea, clamped,
                () -> state.targetTempSet = clamped);
    }

    public void setFrontDefrost(boolean on) {
        sendInt(ChanganVehicleProperties.HVAC_DEFROSTER, ChanganVehicleProperties.AREA_WINDSHIELD_FRONT, on ? 1 : 0,
                () -> state.frontDefrostOn = on);
    }

    public void setRearDefrost(boolean on) {
        sendInt(ChanganVehicleProperties.HVAC_DEFROSTER, ChanganVehicleProperties.AREA_WINDSHIELD_REAR, on ? 1 : 0,
                () -> state.rearDefrostOn = on);
    }

    public void setMaxDefrost(boolean on) {
        sendBoolean(ChanganVehicleProperties.HVAC_MAX_DEFROST_ON, ChanganVehicleProperties.AREA_ALL_HVAC, on,
                () -> state.maxDefrostOn = on);
    }

    public void setSeatHeat(int areaId, int level) {
        int clamped = clamp(level, 0, 3);
        sendInt(ChanganVehicleProperties.HVAC_SEAT_TEMPERATURE, areaId, clamped, () -> {
            if (areaId == ChanganVehicleProperties.AREA_DRIVER) {
                state.driverSeatHeat = clamped;
            } else if (areaId == ChanganVehicleProperties.AREA_PASSENGER) {
                state.passengerSeatHeat = clamped;
            }
        });
    }

    public void setSeatVent(int areaId, int level) {
        int clamped = clamp(level, 0, 3);
        sendInt(ChanganVehicleProperties.HVAC_SEAT_VENTILATION, areaId, clamped, () -> {
            if (areaId == ChanganVehicleProperties.AREA_DRIVER) {
                state.driverSeatVent = clamped;
            } else if (areaId == ChanganVehicleProperties.AREA_PASSENGER) {
                state.passengerSeatVent = clamped;
            }
        });
    }

    public void setSteeringWheelHeat(int level) {
        int clamped = clamp(level, -2, 2);
        sendInt(ChanganVehicleProperties.HVAC_STEERING_WHEEL_HEAT, ChanganVehicleProperties.AREA_GLOBAL, clamped,
                () -> state.steeringWheelHeat = clamped);
    }

    public void setIonizer(boolean on) {
        sendInt(ChanganVehicleProperties.HVAC_ION_GENERATOR_ON, ChanganVehicleProperties.AREA_GLOBAL, on ? 1 : 0,
                () -> state.ionizerOn = on);
    }

    public void setAutoDefog(boolean on) {
        sendInt(ChanganVehicleProperties.HVAC_AUTO_DEFOG_SWITCH, ChanganVehicleProperties.AREA_GLOBAL, on ? 1 : 0,
                () -> state.autoDefogOn = on);
    }

    private void sendInt(int propId, int areaId, int value, Runnable optimisticUpdate) {
        synchronized (lock) {
            if (optimisticUpdate != null) optimisticUpdate.run();
            state.lastEventLog = "Отправка " + ChanganVehicleProperties.hex(propId)
                    + " [Area " + ChanganVehicleProperties.hex(areaId) + "] = " + value;
        }
        notifyAllListeners();

        ioExecutor.execute(() -> {
            CarPropertyManager mgr;
            synchronized (lock) {
                mgr = propertyManager;
            }
            if (mgr == null) return;
            try {
                mgr.setIntProperty(propId, areaId, value);
            } catch (SecurityException se) {
                handleSecurityException("setIntProperty " + ChanganVehicleProperties.hex(propId), se);
            } catch (Throwable t) {
                recordWriteError(propId, areaId, t);
            }
        });
    }

    private void sendFloat(int propId, int areaId, float value, Runnable optimisticUpdate) {
        synchronized (lock) {
            if (optimisticUpdate != null) optimisticUpdate.run();
            state.lastEventLog = "Отправка " + ChanganVehicleProperties.hex(propId)
                    + " [Area " + ChanganVehicleProperties.hex(areaId) + "] = " + value;
        }
        notifyAllListeners();

        ioExecutor.execute(() -> {
            CarPropertyManager mgr;
            synchronized (lock) {
                mgr = propertyManager;
            }
            if (mgr == null) return;
            try {
                mgr.setFloatProperty(propId, areaId, value);
            } catch (SecurityException se) {
                handleSecurityException("setFloatProperty " + ChanganVehicleProperties.hex(propId), se);
            } catch (Throwable t) {
                if (propId == ChanganVehicleProperties.HVAC_TEMPERATURE_SET
                        && areaId == ChanganVehicleProperties.AREA_FRONT_ROW) {
                    try {
                        mgr.setFloatProperty(propId, ChanganVehicleProperties.AREA_DRIVER, value);
                        synchronized (lock) {
                            singleZoneTempArea = ChanganVehicleProperties.AREA_DRIVER;
                        }
                        return;
                    } catch (Throwable ignored) {
                    }
                }
                recordWriteError(propId, areaId, t);
            }
        });
    }

    private void sendBoolean(int propId, int areaId, boolean value, Runnable optimisticUpdate) {
        synchronized (lock) {
            if (optimisticUpdate != null) optimisticUpdate.run();
            state.lastEventLog = "Отправка " + ChanganVehicleProperties.hex(propId)
                    + " [Area " + ChanganVehicleProperties.hex(areaId) + "] = " + value;
        }
        notifyAllListeners();

        ioExecutor.execute(() -> {
            CarPropertyManager mgr;
            synchronized (lock) {
                mgr = propertyManager;
            }
            if (mgr == null) return;
            try {
                mgr.setBooleanProperty(propId, areaId, value);
            } catch (SecurityException se) {
                handleSecurityException("setBooleanProperty " + ChanganVehicleProperties.hex(propId), se);
            } catch (Throwable t) {
                recordWriteError(propId, areaId, t);
            }
        });
    }

    private void handleSecurityException(String where, SecurityException se) {
        Log.e(TAG, "SecurityException at " + where, se);
        updateConnection(
                ClimateState.ConnectionStatus.SECURITY_ERROR,
                "Нет привилегированных прав CarService (SecurityException)",
                where + ": " + safeMsg(se)
        );
    }

    private void recordWriteError(int propId, int areaId, Throwable t) {
        String msg = "Ошибка записи " + ChanganVehicleProperties.hex(propId)
                + " (Area " + ChanganVehicleProperties.hex(areaId) + "): " + safeMsg(t);
        Log.w(TAG, msg, t);
        synchronized (lock) {
            state.lastEventLog = msg;
        }
        notifyAllListeners();
    }

    private void updateConnection(ClimateState.ConnectionStatus status, String message, String log) {
        synchronized (lock) {
            state.connectionStatus = status;
            state.statusMessage = message;
            state.lastEventLog = log;
        }
        notifyAllListeners();
    }

    private void notifyAllListeners() {
        ClimateState snapshot = getCurrentState();
        mainHandler.post(() -> {
            for (Listener listener : listeners) {
                listener.onClimateStateChanged(snapshot);
            }
        });
    }

    private void notifyListener(Listener listener) {
        if (listener == null) return;
        ClimateState snapshot = getCurrentState();
        mainHandler.post(() -> listener.onClimateStateChanged(snapshot));
    }

    public static boolean openStockClimateDeepLink(Context context) {
        try {
            Intent deepLink = new Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(ChanganVehicleProperties.DEEP_LINK_STOCK_CLIMATE)
            );
            deepLink.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(deepLink);
            return true;
        } catch (Throwable ignored) {
        }
        try {
            Intent fallback = context.getPackageManager()
                    .getLaunchIntentForPackage(ChanganVehicleProperties.PKG_STOCK_CLIMATE);
            if (fallback == null) {
                fallback = context.getPackageManager()
                        .getLaunchIntentForPackage(ChanganVehicleProperties.PKG_FALLBACK_CLIMATE);
            }
            if (fallback != null) {
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(fallback);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static Integer parseValidTemp(Object raw) {
        if (!(raw instanceof Number)) return null;
        int val = ((Number) raw).intValue();
        if (val == ChanganVehicleProperties.INVALID_TEMP_SENTINEL || val < -60 || val > 120) {
            return null;
        }
        return val;
    }

    private static Integer parseValidAirQuality(Object raw) {
        if (!(raw instanceof Number)) return null;
        int val = ((Number) raw).intValue();
        if (val == ChanganVehicleProperties.INVALID_TEMP_SENTINEL || val < 0) {
            return null;
        }
        return val;
    }

    private static Float parseValidSetTemp(Object raw) {
        if (!(raw instanceof Number)) return null;
        float val = ((Number) raw).floatValue();
        if (Math.round(val) == ChanganVehicleProperties.INVALID_TEMP_SENTINEL || val < 10.0f || val > 40.0f) {
            return null;
        }
        return Math.round(val * 2.0f) / 2.0f;
    }

    private static int asInt(Object raw, int fallback) {
        if (raw instanceof Number) return ((Number) raw).intValue();
        if (raw instanceof Boolean) return ((Boolean) raw) ? 1 : 0;
        return fallback;
    }

    private static boolean asBoolean(Object raw, boolean fallback) {
        if (raw instanceof Boolean) return (Boolean) raw;
        if (raw instanceof Number) return ((Number) raw).intValue() != 0;
        return fallback;
    }

    private static int clamp(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }

    private static float clampTemp(float temp) {
        float rounded = Math.round(temp * 2.0f) / 2.0f;
        return Math.max(ChanganVehicleProperties.TEMP_MIN_C, Math.min(ChanganVehicleProperties.TEMP_MAX_C, rounded));
    }

    private static String safeMsg(Throwable t) {
        return t != null && t.getMessage() != null ? t.getMessage() : (t != null ? t.getClass().getSimpleName() : "unknown");
    }
}
