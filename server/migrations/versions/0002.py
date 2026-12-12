"""фото профиля"""
import sqlalchemy as sa
from alembic import op

revision = '0002'
down_revision = '0001'


def upgrade() -> None:
    op.add_column('users', sa.Column('avatar', sa.String(length=64), nullable=True))
    op.add_column('users', sa.Column('avatar_rev', sa.Integer(), server_default='0', nullable=False))


def downgrade() -> None:
    op.drop_column('users', 'avatar_rev')
    op.drop_column('users', 'avatar')
