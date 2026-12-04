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

/**
 * Where a lease-mode container stands. {@code STANDBY} watches the lease; {@code PROMOTING} holds it and is catching
 * up; {@code ACTIVE} serves writes; {@code DRAINING} is handing over; {@code EXITING} has lost or released the lease
 * and is on its way out.
 */
public enum HaRole { STANDBY, PROMOTING, ACTIVE, DRAINING, EXITING }
