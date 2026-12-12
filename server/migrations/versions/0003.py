"""отображаемое имя"""
import sqlalchemy as sa
from alembic import op

revision = '0003'
down_revision = '0002'


def upgrade() -> None:
    op.add_column('users', sa.Column('name', sa.String(length=32), nullable=True))


def downgrade() -> None:
    op.drop_column('users', 'name')
