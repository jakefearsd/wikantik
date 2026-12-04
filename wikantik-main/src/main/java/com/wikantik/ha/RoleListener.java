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
package com.wikantik.ha;

/** Told by {@link RoleMachine} when the lease changes hands; both calls arrive on the tick thread. */
public interface RoleListener {

    /** This container now holds the lease at {@code epoch} and is {@link HaRole#PROMOTING}. */
    void acquired( long epoch, TakeoverKind kind );

    /** Another container took the lease; this one is {@link HaRole#EXITING}. */
    void leaseLost();
}
