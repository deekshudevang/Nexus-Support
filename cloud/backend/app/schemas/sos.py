from typing import List, Optional
from pydantic import BaseModel, Field

class SosPacket(BaseModel):
    uuid: str = Field(..., min_length=1, max_length=128)
    senderId: str = Field(..., min_length=1, max_length=128)
    senderName: str = Field(..., min_length=1, max_length=128)
    emergencyType: str = Field(..., min_length=1, max_length=64)
    severity: int = Field(..., ge=1, le=10)
    latitude: Optional[float] = Field(None, ge=-90.0, le=90.0)
    longitude: Optional[float] = Field(None, ge=-180.0, le=180.0)
    gpsFixAvailable: Optional[bool] = Field(None)
    message: str = Field(..., max_length=4096)
    timestamp: int
    status: str = Field(..., min_length=1, max_length=32)
    hopCount: Optional[int] = Field(0, ge=0, le=255)
    originChannel: Optional[str] = Field(None, max_length=32)
    gatewayDeviceId: Optional[str] = Field(None, max_length=128)
    relayDeviceId: Optional[str] = Field(None, max_length=128)
    meshAckAt: Optional[int] = None

class SosReceipt(BaseModel):
    uuid: str
    status: str = "ACKNOWLEDGED"
    synced: bool = True
    incident_status: Optional[str] = None
    responder_ack_at: Optional[int] = None

class SosAckUpdate(BaseModel):
    uuid: str
    incident_status: str
    responder_status: Optional[str] = None
    responder_ack_at: Optional[int] = None

class SosSyncResponse(BaseModel):
    status: str = "success"
    synced_count: int
    receipts: List[SosReceipt] = []
    downlinks: list = []
    sos_acks: List[SosAckUpdate] = []
