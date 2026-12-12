"""адрес телефона для уведомлений через Google"""
import sqlalchemy as sa
from alembic import op

revision = '0005'
down_revision = '0004'


def upgrade() -> None:
    op.add_column('auth_tokens', sa.Column('push_token', sa.String(512), nullable=True))


def downgrade() -> None:
    op.drop_column('auth_tokens', 'push_token')
