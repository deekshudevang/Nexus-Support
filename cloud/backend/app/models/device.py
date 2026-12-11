from typing import Optional
from sqlalchemy import Integer, String, Text
from sqlalchemy.orm import Mapped, mapped_column
from app.core.database import Base


class DeviceModel(Base):
    __tablename__ = "devices"

    id: Mapped[str] = mapped_column(String(128), primary_key=True, index=True)
    device_id: Mapped[str] = mapped_column(String(128), unique=True, nullable=False, index=True)
    public_key_pem: Mapped[str] = mapped_column(Text, nullable=False)
    enrollment_token_id: Mapped[Optional[str]] = mapped_column(String(128), nullable=True)
    role: Mapped[str] = mapped_column(String(32), nullable=False, default="gateway")
    organization_id: Mapped[str] = mapped_column(String(64), nullable=False, default="org-default", index=True)
    status: Mapped[str] = mapped_column(String(32), nullable=False, default="active")
    last_seen_at: Mapped[Optional[int]] = mapped_column(Integer, nullable=True)
    token_version: Mapped[int] = mapped_column(Integer, nullable=False, default=1)
    created_at: Mapped[int] = mapped_column(Integer, nullable=False)
