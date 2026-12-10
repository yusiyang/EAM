import os
from pathlib import Path
import secrets


path = Path(__file__).with_name('.env')
variables = {
    'EAM_DB_PASSWORD': secrets.token_urlsafe(32),
    'EAM_ADMIN_PASSWORD': secrets.token_urlsafe(24),
    'EAM_DEMO_PASSWORD': secrets.token_urlsafe(24),
    'EAM_DEMO_ENABLED': 'true',
    'EAM_WEB_PORT': '18080',
}
try:
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), 'w', encoding='ascii') as file:
        for name, value in variables.items():
            file.write(f'{name}={value}\n')
except FileExistsError:
    print('Existing deploy/.env retained.')
else:
    print('Created deploy/.env with unique local development passwords.')
