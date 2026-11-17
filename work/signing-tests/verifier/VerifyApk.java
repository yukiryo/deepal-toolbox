import com.android.apksig.ApkVerifier;
import java.io.File;
import java.security.MessageDigest;
import java.util.HexFormat;
public final class VerifyApk {
  public static void main(String[] args) throws Exception {
    System.out.println("apk=" + new File(args[0]).getAbsolutePath());
    System.out.println("minCheckedPlatformVersion=" + args[1]);
    var result = new ApkVerifier.Builder(new File(args[0]))
        .setMinCheckedPlatformVersion(Integer.parseInt(args[1])).build().verify();
    System.out.printf("verified=%s v1=%s v2=%s v3=%s%n", result.isVerified(),
        result.isVerifiedUsingV1Scheme(), result.isVerifiedUsingV2Scheme(), result.isVerifiedUsingV3Scheme());
    for (var cert : result.getSignerCertificates()) {
      System.out.println("certificateSubject=" + cert.getSubjectX500Principal());
      System.out.println("certificateSha256=" + HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded())));
    }
    for (var error : result.getErrors()) System.out.println("ERROR: " + error);
    for (var warning : result.getWarnings()) System.out.println("WARNING: " + warning);
    for (var signer : result.getV1SchemeSigners()) {
      for (var error : signer.getErrors()) System.out.println("V1 ERROR: " + error);
      for (var warning : signer.getWarnings()) System.out.println("V1 WARNING: " + warning);
    }
    for (var signer : result.getV2SchemeSigners()) {
      for (var error : signer.getErrors()) System.out.println("V2 ERROR: " + error);
      for (var warning : signer.getWarnings()) System.out.println("V2 WARNING: " + warning);
    }
    if (!result.isVerified()) System.exit(1);
  }
}
