"""Audit the current MD3 release; archived 0.3.0 evidence remains historical."""
import importlib.util
from pathlib import Path
import sys

root = Path(__file__).resolve().parent
module_path = root / "dpi-md3-release-verification/source_audit.py"
if not module_path.is_file():
    module_path = root / "verification/dpi-md3-release/source_audit.py"
sys.dont_write_bytecode = True
spec = importlib.util.spec_from_file_location("current_md3_source_audit", module_path)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
if __name__ == "__main__":
    sys.exit(module.main())
