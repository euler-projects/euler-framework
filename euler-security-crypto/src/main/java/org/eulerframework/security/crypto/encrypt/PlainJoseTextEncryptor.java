/*
 * Copyright 2013-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.eulerframework.security.crypto.encrypt;

import com.nimbusds.jose.Algorithm;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.PlainHeader;
import com.nimbusds.jose.PlainObject;
import org.eulerframework.security.jwk.JwkRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.util.Assert;

import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Unencrypted JOSE {@link TextEncryptor} implementing RFC 7515 §6 / RFC 7518 §3.6
 * Unsecured JOSE Objects ({@code "alg": "none"}) via {@link PlainObject}:
 * <pre>{@code
 * BASE64URL(UTF8({"alg":"none"})).BASE64URL(UTF8(plaintext)).
 * }</pre>
 *
 * <p>Intended strictly for development, testing and unencrypted historical data
 * interoperability; does not use any {@link JwkRepository}. A {@code WARN} log
 * is emitted when {@link #encrypt(String)} is used so accidental activation in
 * production never goes unnoticed.
 */
public final class PlainJoseTextEncryptor implements TextEncryptor {

    /** Standard JOSE unsecured algorithm identifier ({@code "none"}). */
    public static final String ALGORITHM = Algorithm.NONE.getName();

    private static final Logger log = LoggerFactory.getLogger(PlainJoseTextEncryptor.class);
    private static final PlainHeader HEADER = new PlainHeader();

    private final AtomicBoolean warnedOnEncrypt = new AtomicBoolean(false);

    @Override
    public String encrypt(String plaintext) {
        Assert.notNull(plaintext, "plaintext must not be null");
        if (this.warnedOnEncrypt.compareAndSet(false, true)) {
            log.warn("PlainJoseTextEncryptor ('alg={}') is active — values are stored unencrypted in JOSE PlainObject format. "
                    + "Use only for development or testing.", ALGORITHM);
        }
        PlainObject plainObject = new PlainObject(HEADER, new Payload(plaintext.getBytes(StandardCharsets.UTF_8)));
        return plainObject.serialize();
    }

    @Override
    public String decrypt(String ciphertext) {
        Assert.notNull(ciphertext, "ciphertext must not be null");
        PlainObject plainObject;
        try {
            plainObject = PlainObject.parse(ciphertext);
        }
        catch (ParseException ex) {
            throw new IllegalArgumentException("Malformed JOSE PlainObject compact value", ex);
        }
        if (!Algorithm.NONE.equals(plainObject.getHeader().getAlgorithm())) {
            throw new IllegalStateException("PlainJoseTextEncryptor received header with alg '"
                    + plainObject.getHeader().getAlgorithm() + "'");
        }
        byte[] bytes = plainObject.getPayload().toBytes();
        return bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8);
    }
}
