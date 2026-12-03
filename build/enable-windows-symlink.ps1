# The build creates symbolic links, and without the right to create one it fails late, in the middle of a Bazel run.
# The link that this script creates is also the marker: a Bazel wrapper runs the script only while the link is absent.
param([string] $GrantTo)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 3.0

$link = "$env:LOCALAPPDATA\JetBrains\monorepo-bazelisk\symlinks-enabled"
$ERROR_ALREADY_EXISTS = 183
$ERROR_PRIVILEGE_NOT_HELD = 1314

# New-Item of Windows PowerShell 5.1 refuses to create a link without elevation, also when Windows permits it.
Add-Type -Name Native -Namespace EnableWindowsSymlink -MemberDefinition @'
// The function returns a BOOLEAN of one byte. The default marshalling reads four bytes and reports a failure as a success.
[DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
[return: MarshalAs(UnmanagedType.I1)]
static extern bool CreateSymbolicLinkW(string link, string target, int flags);

// Use SYMBOLIC_LINK_FLAG_ALLOW_UNPRIVILEGED_CREATE so Developer Mode satisfies the check.
// Under UAC, Windows removes SeCreateSymbolicLinkPrivilege from the filtered token of an administrator.
const int SYMBOLIC_LINK_FLAG_ALLOW_UNPRIVILEGED_CREATE = 0x2;
const int ERROR_INVALID_PARAMETER = 87;

public static int CreateLink(string link, string target) {
  if (CreateSymbolicLinkW(link, target, SYMBOLIC_LINK_FLAG_ALLOW_UNPRIVILEGED_CREATE)) return 0;
  int error = Marshal.GetLastWin32Error();
  if (error != ERROR_INVALID_PARAMETER) return error;
  return CreateSymbolicLinkW(link, target, 0) ? 0 : Marshal.GetLastWin32Error();
}

[DllImport("advapi32.dll", SetLastError = true)]
static extern bool GetTokenInformation(IntPtr token, int infoClass, out int info, int length, out int returnLength);
const int TokenElevationType = 18, TokenElevationTypeLimited = 3;

public static bool IsFilteredAdminToken() {
  using (var identity = System.Security.Principal.WindowsIdentity.GetCurrent()) {
    int elevationType, returnLength;
    return GetTokenInformation(identity.Token, TokenElevationType, out elevationType, sizeof(int), out returnLength)
      && elevationType == TokenElevationTypeLimited;
  }
}

// Windows has no command that adds one account to a right. secedit replaces the whole member list of the right.
[DllImport("advapi32.dll")]
static extern int LsaOpenPolicy(IntPtr system, ref LSA_OBJECT_ATTRIBUTES attributes, int access, out IntPtr policy);
[DllImport("advapi32.dll")]
static extern int LsaAddAccountRights(IntPtr policy, byte[] sid, LSA_UNICODE_STRING[] rights, int count);
[DllImport("advapi32.dll")]
static extern int LsaNtStatusToWinError(int status);

[StructLayout(LayoutKind.Sequential)]
struct LSA_OBJECT_ATTRIBUTES {
  public int Length; public IntPtr RootDirectory, ObjectName; public int Attributes;
  public IntPtr SecurityDescriptor, SecurityQualityOfService;
}
[StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
struct LSA_UNICODE_STRING { public ushort Length, MaximumLength; public string Buffer; }
const int POLICY_CREATE_ACCOUNT = 0x10, POLICY_LOOKUP_NAMES = 0x800;

public static int Grant(string sid) {
  var account = new System.Security.Principal.SecurityIdentifier(sid);
  var accountBytes = new byte[account.BinaryLength];
  account.GetBinaryForm(accountBytes, 0);
  var attributes = new LSA_OBJECT_ATTRIBUTES();
  IntPtr policy;
  int status = LsaOpenPolicy(IntPtr.Zero, ref attributes, POLICY_LOOKUP_NAMES | POLICY_CREATE_ACCOUNT, out policy);
  if (status == 0) {
    var right = "SeCreateSymbolicLinkPrivilege";
    var size = (ushort)(right.Length * 2);
    var name = new LSA_UNICODE_STRING { Buffer = right, Length = size, MaximumLength = (ushort)(size + 2) };
    status = LsaAddAccountRights(policy, accountBytes, new[] { name }, 1);
  }
  return LsaNtStatusToWinError(status);
}
'@

if ($GrantTo) { exit [EnableWindowsSymlink.Native]::Grant($GrantTo) }

New-Item -ItemType Directory -Path (Split-Path $link) -Force | Out-Null
$errorCode = [EnableWindowsSymlink.Native]::CreateLink($link, $PSCommandPath)
if ($errorCode -eq $ERROR_PRIVILEGE_NOT_HELD) {
  Write-Host 'The build needs symbolic links, and this Windows account cannot create one.'
  if ([EnableWindowsSymlink.Native]::IsFilteredAdminToken()) {
    Write-Host 'UAC removes the right to create symbolic links from an administrator account.'
    Write-Host 'Turn on Developer Mode in Windows Settings (For developers), then run the build again.'
    exit 1
  }
  Write-Host 'Approve the next request. It gives this account the right to create symbolic links.'
  # The elevated process can run as another account, an administrator, so it gets the SID of this account.
  $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
  $grant = Start-Process (Get-Process -Id $PID).Path -Verb RunAs -WindowStyle Hidden -Wait -PassThru -ArgumentList `
    "-NoLogo -NoProfile -ExecutionPolicy Bypass -File `"$PSCommandPath`" -GrantTo $sid"
  if ($grant.ExitCode -ne 0) {
    throw "Cannot give the right to create symbolic links: $((New-Object ComponentModel.Win32Exception $grant.ExitCode).Message)"
  }
  Write-Host 'The right starts at the next sign-in. Sign out of Windows, sign in, then run the build again.'
  exit 1
}
# Another Bazel call can create the link first.
if ($errorCode -notin 0, $ERROR_ALREADY_EXISTS) {
  throw "Cannot create the symbolic link ${link}: $((New-Object ComponentModel.Win32Exception $errorCode).Message)"
}
