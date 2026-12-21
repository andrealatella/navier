package com.navier.app.core

object Config {
    const val USER_AGENT = "NAVIER/1.0 (storm chasing nowcasting, Italia)"

    const val DPC_API = "https://radar-api.protezionecivile.it"
    const val RADAR_POLL_MS = 60_000L
    const val RADAR_SLOT_MS = 300_000L
    const val RADAR_STALE_MS = 900_000L
    const val PRODUCTS_STALE_MS = 1_200_000L
    const val SRI_SAMPLE_RADIUS_KM = 5.0

    const val RAINVIEWER_MAPS = "https://api.rainviewer.com/public/weather-maps.json"
    const val RAINVIEWER_POLL_MS = 150_000L
    const val RAINVIEWER_MAX_ZOOM = 7f

    const val OPENMETEO_URL = "https://api.open-meteo.com/v1/forecast"
    const val OPENMETEO_MODEL = "italia_meteo_arpae_icon_2i"
    const val METEO_REFRESH_MS = 3_600_000L
    const val METEO_RETRY_MS = 300_000L
    const val METEO_STEP_DEG = 1.0

    const val OUTLOOK_REFRESH_MS = 21_600_000L
    const val OUTLOOK_RETRY_MS = 3_600_000L
    const val BULLETIN_REFRESH_MS = 10_800_000L
    const val BULLETIN_RETRY_MS = 1_800_000L

    const val OSRM_URL = "https://router.project-osrm.org"
    const val ORS_URL = "https://api.openrouteservice.org"
    const val INTERCEPT_HORIZON_MIN = 30.0
    const val INTERCEPT_HORIZON_MAX_MIN = 60.0
    const val INTERCEPT_LATE_MIN = 10.0
    const val INTERCEPT_OFFSET_KM = 8.0
    const val INTERCEPT_EDGE_KM = 5.0
    const val INTERCEPT_DRIFT_FACTOR = 0.22
    const val INTERCEPT_SEVERE_EXTRA_KM = 2.5
    const val INTERCEPT_EXTRA_MAX_KM = 8.0
    const val INFLOW_MIN_MS = 2.5
    const val INFLOW_EXTRA_MIN = 15.0
    const val ROAD_MIN_PER_KM = 1.2

    const val HAZARD_SEV = 40
    const val HAZARD_DBZ = 50.0
    const val HAZARD_MARGIN_KM = 3.0
    const val HAZARD_DETOUR_MARGIN_KM = 4.0
    const val HAZARD_DWELL_MIN = 15.0
    const val HAZARD_HORIZON_MIN = 60.0
    const val HAZARD_MIN_MINUTES = 1.0
    const val HAZARD_SOON_MS = 1_200_000L
    const val DETOUR_TRIES = 3
    const val DETOUR_QUICK_MIN = 8.0
    const val DETOUR_EXTRA_MIN = 30.0

    const val ELEVATION_URL = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium"
    const val ELEVATION_ZOOM = 11
    const val VANTAGE_SIDE_KM = 7.0
    const val VANTAGE_DEPTH_KM = 8.0
    const val VANTAGE_BLOCK_KM = 1.5
    const val VANTAGE_WIDTH_KM = 6.0
    const val VANTAGE_BEFORE_MIN = 10.0
    const val VANTAGE_AFTER_MIN = 15.0
    const val VANTAGE_CLEAR_M = 200.0
    const val VANTAGE_BLIND_M = 1_500.0
    const val VANTAGE_OPEN = 0.9
    const val VANTAGE_KEEP = 0.6
    const val VANTAGE_GAIN = 0.15
    const val VANTAGE_EXTRA_MIN = 12.0
    const val VANTAGE_COST_PER_MIN = 0.015
    const val VANTAGE_COST_PER_KM = 0.01
    const val VANTAGE_TRIES = 3
    const val VANTAGE_BUDGET_MS = 10_000L
    const val TUNNEL_GRADE = 0.24
    const val TUNNEL_CHECK_KM = 1.5

    const val MAPS_PACKAGE = "com.google.android.apps.maps"
    const val STEER_MOVE_KM = 3.0
    const val CELL_STEADY_KMH = 5.0
    const val STEER_INTERVAL_MS = 600_000L
    const val STEER_FINAL_MIN = 5.0
    const val STEER_CANCEL_MS = 10_000L
    const val STEER_RETRY_MS = 30_000L
    const val STEER_TURN_DEG = 20.0
    const val STEER_ARRIVED_KM = 0.5
    const val STEER_HANDOFF_KM = 1.5
    const val STEER_LOST_RADARS = 3
    const val POSITION_STALE_MS = 120_000L

    const val GEMINI_URL = "https://generativelanguage.googleapis.com/v1beta/models"
    const val GEMINI_MODEL = "gemini-3.1-flash-lite"
    const val COPILOT_INTERVAL_MS = 90_000L
    const val COPILOT_DAILY_LIMIT = 300
    const val COPILOT_TEMPERATURE = 0.4
    const val COPILOT_MAX_TOKENS = 512

    const val DBZ_CORE = 45.0
    const val DBZ_ENVELOPE = 35.0
    const val MIN_AREA_KM2 = 20.0
    const val TRACK_GATE_KMH = 140.0
    const val TRACK_MAX_MISSES = 2
    const val TRACK_AREA_STABLE = 1.20
    const val TRACK_AREA_JUMP = 1.65
    const val TRACK_IMPULSE_KMH = 50.0
    const val TRACK_MAX_SPEED_KMH = 120.0
    const val CONE_HALF_30_DEG = 20.0
    const val CONE_HALF_60_DEG = 30.0
    const val CONE_SPEED_MARGIN = 1.20
    const val CONE_RADIAL_PAD_KM = 3.0
    const val SIMPLIFY_M = 1_110.0

    const val SEV_W_DBZ = 35.0
    const val SEV_W_LIGHTNING = 25.0
    const val SEV_W_AREA = 15.0
    const val SEV_W_TREND = 15.0
    const val SEV_W_CAPE = 10.0
    const val SEV_DBZ_LO = 40.0
    const val SEV_DBZ_HI = 65.0
    const val SEV_LIGHTNING_HI = 60.0
    const val SEV_AREA_LO = 20.0
    const val SEV_AREA_HI = 400.0
    const val SEV_CAPE_LO = 500.0
    const val SEV_CAPE_HI = 3_000.0

    const val SUPERCELL_MIN_LIFE_S = 2_700.0
    const val SUPERCELL_DBZ_MIN = 55.0
    const val SUPERCELL_DBZ_WINDOW_S = 1_200.0
    const val SUPERCELL_LIGHTNING_MIN = 15.0
    const val SUPERCELL_DEVIATION_DEG = 25.0
    const val SUPERCELL_MAX_DEVIATION_DEG = 85.0
    const val SUPERCELL_MIN_SHEAR_MS = 12.0
    const val SUPERCELL_MIN_SPEED_KMH = 15.0
    const val SUPERCELL_MIN_FLOW_MS = 5.0

    const val STRIKE_WINDOW_MS = 900_000L
    const val CLUSTER_EPS_KM = 6.0
    const val CLUSTER_MIN_SAMPLES = 6
    const val CLUSTER_WINDOW_MS = 600_000L
    const val JUMP_MIN_RATE = 10.0
    const val JUMP_FACTOR = 2.0
    const val JUMP_SLOT_MS = 60_000L
    const val JUMP_HISTORY_SLOTS = 12
    const val JUMP_MIN_SLOTS = 4

    const val ALERT_COOLDOWN_S = 180.0
    const val LIGHTNING_NEAR_KM = 5.0
    const val LIGHTNING_NEAR_OFF_KM = 8.0
    const val LIGHTNING_NEAR_WINDOW_MS = 120_000L
    const val CELL_INBOUND_SEV = 50
    const val CELL_INBOUND_OFF_SEV = 40
    const val CELL_INBOUND_ETA_MIN = 15.0
    const val ESCAPE_CLEAR_KM = 5.0
    const val CELL_OVERHEAD_KM = 2.0
    const val CELL_OVERHEAD_OFF_KM = 4.0
    const val HAIL_DBZ_P2 = 55.0
    const val HAIL_DBZ_P1 = 60.0
    const val HAIL_ZONE_KM = 20.0
    const val HAIL_CAPE_MIN = 1_500.0
    const val HAIL_POH_MIN = 0.6
    const val FLASH_FLOOD_SRI = 30.0
    const val JUMP_RANGE_KM = 50.0
    const val NEW_STRONG_SEV = 65
    const val NEW_STRONG_KM = 50.0
    const val NEW_STRONG_NEAR_KM = 25.0
    const val WEAKENING_DROP = 0.30
    const val WEAKENING_WINDOW_S = 900.0
    const val STALE_RADAR_S = 900.0
    const val STALE_RADAR_OFF_S = 600.0
    const val STALE_LIGHTNING_S = 180.0
    const val STALE_GRACE_MS = 90_000L

    const val TICK_MS = 10_000L

    const val ITALY_W = 5.5
    const val ITALY_E = 20.5
    const val ITALY_S = 35.0
    const val ITALY_N = 48.5
}
