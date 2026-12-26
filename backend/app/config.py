import os
from pydantic import BaseModel, Field, field_validator


class Settings(BaseModel):
    app_name: str = "ORBIT TRADE AI"
    version: str = "0.2.0"
    starting_cash: float = 10_000.0
    max_risk_per_trade_pct: float = 1.0
    max_total_open_risk_pct: float = 2.0
    max_daily_loss_pct: float = 3.0
    demo_only: bool = True
    market_data_mode: str = Field(default_factory=lambda: os.getenv("MARKET_DATA_MODE", "demo").strip().lower())
    twelve_data_api_key: str = Field(default_factory=lambda: os.getenv("TWELVE_DATA_API_KEY", "").strip())
    groq_api_key: str = Field(default_factory=lambda: os.getenv("GROQ_API_KEY", "").strip())
    groq_model: str = Field(default_factory=lambda: os.getenv("GROQ_MODEL", "openai/gpt-oss-20b").strip())
    market_data_timeout_seconds: float = 8.0
    api_token: str = Field(default_factory=lambda: os.getenv("ORBIT_API_TOKEN", "").strip())
    environment: str = Field(default_factory=lambda: os.getenv("ORBIT_ENV", "development").strip().lower())
    cors_allowed_origins: list[str] = Field(default_factory=lambda: [x.strip() for x in os.getenv("CORS_ALLOWED_ORIGINS", "").split(",") if x.strip()])

    @field_validator("market_data_mode")
    @classmethod
    def validate_market_data_mode(cls, value: str) -> str:
        if value not in {"demo", "live", "amarkets_mt5"}:
            raise ValueError("MARKET_DATA_MODE must be demo, live, or amarkets_mt5")
        return value


settings = Settings()
