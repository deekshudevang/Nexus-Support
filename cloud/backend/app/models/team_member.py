from sqlalchemy import ForeignKey, Integer, String, UniqueConstraint
from sqlalchemy.orm import Mapped, mapped_column
from app.core.database import Base


class TeamMemberModel(Base):
    __tablename__ = "team_members"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    team_id: Mapped[str] = mapped_column(String(128), ForeignKey("teams.id", ondelete="CASCADE"), nullable=False, index=True)
    responder_id: Mapped[str] = mapped_column(String(128), ForeignKey("responders.id", ondelete="CASCADE"), nullable=False, index=True)
    joined_at: Mapped[int] = mapped_column(Integer, nullable=False)

    __table_args__ = (
        UniqueConstraint("team_id", "responder_id", name="uq_team_members_team_responder"),
    )
