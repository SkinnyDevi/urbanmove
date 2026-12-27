package com.urbanmove.profiles.architecture.ports.out.persistence;

import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.ports.out.Lookup;

/** Puerto de salida de lectura de perfiles por identificador de usuario. */
public interface ProfileReader {

    Lookup<Profile> findById(UserId userId);
}
