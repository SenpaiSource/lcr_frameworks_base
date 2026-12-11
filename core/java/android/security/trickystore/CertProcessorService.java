/*
 * Copyright (C) 2026 crDroid Android Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package android.security.trickystore;

import android.app.ActivityThread;
import android.hardware.security.keymint.KeyParameter;
import android.hardware.security.keymint.Tag;
import android.os.Binder;
import android.os.Build;
import android.os.Process;
import android.os.ServiceManager;
import android.security.keymaster.KeymasterDefs;
import android.security.postprocessor.CertificateChain;
import android.security.postprocessor.IKeystoreCertificatePostProcessor;
import android.security.postprocessor.KeyMaterial;
import android.util.Log;

import com.android.internal.org.bouncycastle.asn1.ASN1Encodable;
import com.android.internal.org.bouncycastle.asn1.ASN1InputStream;
import com.android.internal.org.bouncycastle.asn1.ASN1OctetString;
import com.android.internal.org.bouncycastle.asn1.ASN1Sequence;
import com.android.internal.org.bouncycastle.asn1.ASN1Set;
import com.android.internal.org.bouncycastle.asn1.ASN1TaggedObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import javax.security.auth.x500.X500Principal;

/**
 * @hide
 */
public final class CertProcessorService extends IKeystoreCertificatePostProcessor.Stub {
    private static final String TAG = "CertProcessorService";
    private static final SecureRandom SERIAL_RANDOM = new SecureRandom();

    static final String SERVICE_NAME = "trickystore_cert_processor.service";

    private static void enforceTrustedCaller() {
        final int callingUid = Binder.getCallingUid();
        if (callingUid != Process.KEYSTORE_UID
                && callingUid != Process.SYSTEM_UID
                && callingUid != Process.ROOT_UID) {
            throw new SecurityException("Unauthorized caller UID: " + callingUid);
        }
    }

    private static String[] extractPackagesFromLeaf(X509Certificate leaf) {
        byte[] extValue = leaf.getExtensionValue(CertificateGenerator.ATTESTATION_OID.getId());
        if (extValue == null) return null;
        try (ASN1InputStream extStream = new ASN1InputStream(extValue)) {
            ASN1OctetString outer = ASN1OctetString.getInstance(extStream.readObject());
            try (ASN1InputStream descStream = new ASN1InputStream(outer.getOctets())) {
                ASN1Sequence desc = ASN1Sequence.getInstance(descStream.readObject());
                if (desc == null || desc.size() < 7) return null;
                ASN1Sequence sw = ASN1Sequence.getInstance(desc.getObjectAt(6));
                for (ASN1Encodable entry : sw) {
                    ASN1TaggedObject tagged = ASN1TaggedObject.getInstance(entry);
                    if (tagged.getTagNo() != 709) continue;
                    byte[] aaidBytes = ASN1OctetString.getInstance(
                            tagged.getBaseObject()).getOctets();
                    ASN1Sequence aaid = ASN1Sequence.getInstance(aaidBytes);
                    if (aaid == null || aaid.size() < 1) return null;
                    ASN1Set pkgInfos = ASN1Set.getInstance(aaid.getObjectAt(0));
                    List<String> packages = new ArrayList<>(pkgInfos.size());
                    for (ASN1Encodable pkgEntry : pkgInfos) {
                        ASN1Sequence pkgSeq = ASN1Sequence.getInstance(pkgEntry);
                        if (pkgSeq == null || pkgSeq.size() < 1) continue;
                        byte[] nameBytes = ASN1OctetString.getInstance(
                                pkgSeq.getObjectAt(0)).getOctets();
                        if (nameBytes.length > 0) {
                            packages.add(new String(nameBytes, StandardCharsets.UTF_8));
                        }
                    }
                    return packages.isEmpty() ? null : packages.toArray(new String[0]);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to extract packages from attestation leaf: " + e);
        }
        return null;
    }

    @Override
    public CertificateChain processKeystoreCertificates(CertificateChain in) {
        enforceTrustedCaller();
        if (in == null || in.leafCertificate == null || in.leafCertificate.length == 0) {
            return in;
        }
        final long token = Binder.clearCallingIdentity();
        try {
            TrickyStoreService service = TrickyStoreService.getInstance();
            if (!service.hasKeyboxes()) {
                return in;
            }

            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            X509Certificate leaf = (X509Certificate) factory.generateCertificate(
                    new ByteArrayInputStream(in.leafCertificate));
            String[] packages = extractPackagesFromLeaf(leaf);
            if (packages == null || !service.isAttestationTarget(0, packages)) {
                return in;
            }

            Collection<? extends Certificate> rest = (in.remainingChain == null
                    || in.remainingChain.length == 0)
                    ? Collections.emptyList()
                    : factory.generateCertificates(new ByteArrayInputStream(in.remainingChain));

            List<Certificate> chain = new ArrayList<>(rest.size() + 1);
            chain.add(leaf);
            chain.addAll(rest);
            Certificate[] original = chain.toArray(new Certificate[0]);

            Certificate[] hacked = CertificateHacker.hackCertificateChain(original, packages);
            if (hacked == null || hacked == original || hacked.length == 0) {
                return in;
            }

            CertificateChain out = new CertificateChain();
            out.leafCertificate = hacked[0].getEncoded();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            for (int i = 1; i < hacked.length; i++) {
                baos.write(hacked[i].getEncoded());
            }
            out.remainingChain = baos.toByteArray();
            Log.i(TAG, "Re-signed attestation leaf with keybox (" + hacked.length
                    + " certificates)");
            return out;
        } catch (CertificateException | IOException e) {
            Log.w(TAG, "Failed to post-process certificate chain: " + e);
            return in;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    @Override
    public KeyMaterial generateSoftwareAttestation(
            KeyParameter[] params, int securityLevel, int callerUid) {
        enforceTrustedCaller();
        final long token = Binder.clearCallingIdentity();
        try {
            TrickyStoreService service = TrickyStoreService.getInstance();
            if (!service.hasKeyboxes()) {
                throw new IllegalStateException("No keybox available for software attestation");
            }
            String[] packages = null;
            try {
                if (ActivityThread.getPackageManager() != null) {
                    packages = ActivityThread.getPackageManager()
                            .getPackagesForUid(callerUid);
                }
            } catch (Exception ignored) {
            }
            if (packages == null || !service.isAttestationTarget(callerUid, packages)) {
                throw new IllegalStateException("Caller UID " + callerUid + " is not targeted");
            }

            CertificateGenerator.KeyGenParameters kpParams =
                    new CertificateGenerator.KeyGenParameters();
            kpParams.packages = packages;
            if (params != null) {
                for (KeyParameter p : params) {
                    int tag = p.tag;
                    if (tag == Tag.ALGORITHM) {
                        kpParams.algorithm = p.value.getAlgorithm();
                    } else if (tag == Tag.KEY_SIZE) {
                        kpParams.keySize = p.value.getInteger();
                    } else if (tag == Tag.EC_CURVE) {
                        kpParams.ecCurve = p.value.getEcCurve();
                    } else if (tag == Tag.PURPOSE) {
                        kpParams.purpose.add(p.value.getKeyPurpose());
                    } else if (tag == Tag.DIGEST) {
                        kpParams.digest.add(p.value.getDigest());
                    } else if (tag == Tag.PADDING) {
                        kpParams.padding.add(p.value.getPaddingMode());
                    } else if (tag == Tag.ATTESTATION_CHALLENGE) {
                        kpParams.attestationChallenge = p.value.getBlob();
                    } else if (tag == Tag.RSA_PUBLIC_EXPONENT) {
                        kpParams.rsaPublicExponent = BigInteger.valueOf(p.value.getLongInteger());
                    } else if (tag == Tag.RSA_OAEP_MGF_DIGEST) {
                        kpParams.rsaOaepMgfDigest.add(p.value.getDigest());
                    } else if (tag == Tag.CERTIFICATE_SERIAL) {
                        kpParams.certificateSerial = new BigInteger(1, p.value.getBlob());
                    } else if (tag == Tag.CERTIFICATE_NOT_BEFORE) {
                        kpParams.certificateNotBefore = new Date(p.value.getDateTime());
                    } else if (tag == Tag.CERTIFICATE_NOT_AFTER) {
                        kpParams.certificateNotAfter = new Date(p.value.getDateTime());
                    } else if (tag == Tag.CERTIFICATE_SUBJECT) {
                        kpParams.certificateSubject = new X500Principal(p.value.getBlob());
                    }
                }
            }

            if (kpParams.algorithm == 0) {
                kpParams.algorithm = KeymasterDefs.KM_ALGORITHM_EC;
            }
            if (kpParams.keySize == 0) {
                kpParams.keySize = kpParams.algorithm == KeymasterDefs.KM_ALGORITHM_RSA ? 2048 : 256;
            }
            if (kpParams.certificateSubject == null) {
                kpParams.certificateSubject = new X500Principal("CN=Android Keystore Key");
            }
            if (kpParams.certificateSerial == null) {
                kpParams.certificateSerial = new BigInteger(63, SERIAL_RANDOM).setBit(0);
            }
            if (kpParams.certificateNotBefore == null) {
                kpParams.certificateNotBefore = new Date();
            }
            if (kpParams.certificateNotAfter == null) {
                Calendar cal = Calendar.getInstance();
                cal.add(Calendar.YEAR, 1);
                kpParams.certificateNotAfter = cal.getTime();
            }

            kpParams.brand = identityBytes(Build.BRAND_FOR_ATTESTATION, Build.BRAND);
            kpParams.device = identityBytes(Build.DEVICE_FOR_ATTESTATION, Build.DEVICE);
            kpParams.product = identityBytes(Build.PRODUCT_FOR_ATTESTATION, Build.PRODUCT);
            kpParams.manufacturer = identityBytes(
                    Build.MANUFACTURER_FOR_ATTESTATION, Build.MANUFACTURER);
            kpParams.model = identityBytes(Build.MODEL_FOR_ATTESTATION, Build.MODEL);

            KeyPair kp = CertificateGenerator.generateKeyPair(kpParams);
            if (kp == null) {
                throw new IllegalStateException("Failed to generate software key pair");
            }
            List<Certificate> chain = CertificateGenerator.generateCertificateChain(
                    kp, kpParams, securityLevel, callerUid);
            if (chain == null || chain.isEmpty()) {
                throw new IllegalStateException("Failed to generate software certificate chain");
            }

            KeyMaterial out = new KeyMaterial();
            out.keyData = kp.getPrivate().getEncoded();
            try {
                out.certificate = chain.get(0).getEncoded();
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                for (int i = 1; i < chain.size(); i++) {
                    baos.write(chain.get(i).getEncoded());
                }
                out.certificateChain = baos.toByteArray();
            } catch (IOException | CertificateException e) {
                throw new IllegalStateException("Failed to encode software certificate", e);
            }
            Log.i(TAG, "Generated software attestation (" + chain.size() + " certificates)");
            return out;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static byte[] identityBytes(String forAttestation, String fallback) {
        String value = (forAttestation == null || forAttestation.isEmpty()
                || "unknown".equalsIgnoreCase(forAttestation)) ? fallback : forAttestation;
        return (value == null || value.isEmpty())
                ? null : value.getBytes(StandardCharsets.UTF_8);
    }

    public static void register() {
        try {
            ServiceManager.addService(SERVICE_NAME, new CertProcessorService());
            Log.i(TAG, "Registered " + SERVICE_NAME);
        } catch (Throwable t) {
            Log.e(TAG, "Failed to register " + SERVICE_NAME, t);
        }
    }
}
