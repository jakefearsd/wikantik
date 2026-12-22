/* 
    Licensed to the Apache Software Foundation (ASF) under one
    or more contributor license agreements.  See the NOTICE file
    distributed with this work for additional information
    regarding copyright ownership.  The ASF licenses this file
    to you under the Apache License, Version 2.0 (the
    "License"); you may not use this file except in compliance
    with the License.  You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing,
    software distributed under the License is distributed on an
    "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
    KIND, either express or implied.  See the License for the
    specific language governing permissions and limitations
    under the License.  
 */
package com.wikantik.util;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;


/**
 *  Provides static helper functions for serializing different objects.
 *  
 *  @since 2.8
 */
public final class Serializer
{
    /**
     * Prefix used to indicated that a serialized item was encoded with Base64.
     */
    static final String BASE64_PREFIX = "base64 ";

    /**
     * Set of classes that are safe to deserialize. Only standard JDK collection
     * and value types used by user profile attributes are allowed.
     */
    private static final Set<String> SAFE_CLASSES = Set.of(
        "java.util.HashMap", "java.util.LinkedHashMap", "java.util.TreeMap",
        "java.util.ArrayList", "java.util.HashSet", "java.util.LinkedHashSet", "java.util.TreeSet",
        "java.lang.String", "java.lang.Integer", "java.lang.Long",
        "java.lang.Boolean", "java.lang.Float", "java.lang.Double",
        "java.lang.Number", "java.lang.Enum", "java.util.Date"
    );

    /**
     * ObjectInputFilter whitelist that restricts deserialization to safe JDK
     * collection and value types. Array types of allowed classes and JDK-internal
     * types (e.g. {@code HashMap$Node[]}) are permitted, but any non-whitelisted
     * concrete class is rejected, blocking arbitrary class instantiation attacks.
     */
    private static final ObjectInputFilter SAFE_FILTER = filterInfo -> {
        final Class<?> clazz = filterInfo.serialClass();
        if ( clazz == null ) {
            // Not a class check (e.g., depth/reference check) -- allow
            return ObjectInputFilter.Status.UNDECIDED;
        }
        // Allow array types whose component is either primitive or whitelisted
        if ( clazz.isArray() ) {
            Class<?> component = clazz.getComponentType();
            if ( component.isPrimitive() || SAFE_CLASSES.contains( component.getName() ) ) {
                return ObjectInputFilter.Status.ALLOWED;
            }
            // Allow JDK-internal array types used by collections (e.g. HashMap$Node[])
            if ( component.getName().startsWith( "java.util." ) ) {
                return ObjectInputFilter.Status.ALLOWED;
            }
            return ObjectInputFilter.Status.REJECTED;
        }
        if ( SAFE_CLASSES.contains( clazz.getName() ) ) {
            return ObjectInputFilter.Status.ALLOWED;
        }
        return ObjectInputFilter.Status.REJECTED;
    };

    /**
     *  Prevent instantiation.
     */
    private Serializer()
    {}
    
    /**
     * Deserializes a Base64-encoded String into a HashMap. Both the keys and values
     * must implement {@link java.io.Serializable}.
     * Only the JDK collection and value classes in an allow-list may appear in the stream; anything else is rejected
     * by the {@link ObjectInputFilter} and surfaces as an {@link java.io.InvalidClassException} (an {@code IOException}).
     * @param rawString the String contents containing the map to be deserialized
     * @return the attributes, parsed into a Map
     * @throws IOException if the stream is corrupt or holds a class outside the allow-list
     * @throws IllegalArgumentException if {@code rawString} is not valid Base64
     * @throws ClassCastException if the stream's root object is not a {@code HashMap}
     */
    @SuppressWarnings("unchecked")
    public static Map< String, ? extends Serializable > deserializeFromBase64(final String rawString ) throws IOException {
        // Decode from Base64-encoded String to byte array
        final byte[] decodedBytes = Base64.getDecoder().decode( rawString.getBytes( StandardCharsets.UTF_8 ) );
        
        // Deserialize from the input stream to the Map
        final InputStream bytesIn = new ByteArrayInputStream( decodedBytes );
        try( ObjectInputStream in = new ObjectInputStream( bytesIn ) ) {
            in.setObjectInputFilter( SAFE_FILTER );
            return ( HashMap< String, Serializable > )in.readObject();
        } catch ( final ClassNotFoundException e ) {
            throw new IOException( "Could not deserialiaze user profile attributes. Reason: " + e.getMessage(), e );
        }
    }

    /**
     * Serializes a Map and formats it into a Base64-encoded String. For ease of serialization, the Map contents
     * are first copied into a HashMap, then serialized into a byte array that is encoded as a Base64 String.
     * @param map the Map to serialize
     * @return a String representing the serialized form of the Map
     * @throws IOException If serialization cannot be done
     */
    public static String serializeToBase64(final Map< String, Serializable > map ) throws IOException {
        // Load the Map contents into a defensive HashMap
        final Map<String, Serializable> serialMap = new HashMap<>(map);
        
        // Serialize the Map to an output stream
        final ByteArrayOutputStream bytesOut = new ByteArrayOutputStream();
        final ObjectOutputStream out = new ObjectOutputStream( bytesOut );
        out.writeObject( serialMap );
        out.close();
        
        // Transform to Base64-encoded String
        final byte[] result = Base64.getEncoder().encode( bytesOut.toByteArray() );
        return new String( result, StandardCharsets.UTF_8 ) ;
    }

}
